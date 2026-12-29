package com.endava.cats.args;

import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.JsonUtils;
import jakarta.inject.Singleton;
import lombok.Getter;
import lombok.Setter;
import picocli.CommandLine;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Holds arguments related to different customizations supported by CATS when running the Fuzzers.
 */
@Singleton
@Getter
public class ProcessingArguments {
    public static final int DEFAULT_LARGE_STRINGS_SIZE = 4096;
    public static final int EXTREME_LARGE_STRINGS_SIZE = 40000;
    public static final int DEFAULT_URL_UNICODE_STRINGS_SIZE = 512;
    public static final int DEFAULT_LARGE_NUMBERS_SIZE = 500;
    public static final int DEFAULT_OVERFLOW_ARRAY_SIZE = 1100;
    public static final int DEFAULT_OVERFLOW_ARRAY_MAX_BYTES = 65536;
    public static final int DEFAULT_OVERFLOW_MAP_SIZE = 500;
    public static final int DEFAULT_RANDOM_HEADERS_NUMBER = 1000;
    public static final int EXTREME_RANDOM_HEADERS_NUMBER = 10000;

    @Setter
    @CommandLine.Option(names = {"--fieldsFuzzingStrategy"},
            description = "The strategy used by RemoveFieldsFuzzer: @|bold,underline ONEBYONE|@ (1 request per field), @|bold,underline PAIRWISE|@ (ONEBYONE plus a covering array over optional fields: 5 extra requests for 10 optional fields, 6 for 15, 7 for 35, 8 for 56, 9 for 126), @|bold,underline SIZE|@ (subsets up to --maxFieldsToRemove), or @|bold,underline POWERSET|@ (all 2^n subsets). Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private FuzzingData.SetFuzzingStrategy fieldsFuzzingStrategy = FuzzingData.SetFuzzingStrategy.ONEBYONE;

    @Setter
    @CommandLine.Option(names = {"--maxFieldsToRemove"},
            description = "The maximum number of fields that will be removed from a request when using the @|bold,underline SIZE|@ fieldsFuzzingStrategy")
    private int maxFieldsToRemove;

    @Setter
    @CommandLine.Option(names = {"--interactionStrength"}, defaultValue = "2",
            description = "The interaction strength (2 or 3) used when @|bold,underline --fieldsFuzzingStrategy=PAIRWISE|@ is active (2 = Kleitman-Spencer pairwise covering array; 3 = 3-way binary IPOG covering array). Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int interactionStrength = 2;

    @CommandLine.Option(names = {"--edgeSpacesStrategy"},
            description = "This can be either @|bold,underline VALIDATE_AND_TRIM|@ or @|bold,underline TRIM_AND_VALIDATE|@. It can be used to specify what CATS should expect when sending trailing and leading spaces valid values within fields. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private TrimmingStrategy edgeSpacesStrategy = TrimmingStrategy.TRIM_AND_VALIDATE;

    @CommandLine.Option(names = {"--sanitizationStrategy"},
            description = "This can be either @|bold,underline SANITIZE_AND_VALIDATE|@ or @|bold,underline VALIDATE_AND_SANITIZE|@. It can be used to specify what CATS should expect when sending Unicode Control Chars and Other Symbols within the fields. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private SanitizationStrategy sanitizationStrategy = SanitizationStrategy.SANITIZE_AND_VALIDATE;

    @CommandLine.Option(names = {"--useExamples"}, negatable = true, fallbackValue = "true",
            description = "When set to @|bold true|@, it will use request body examples, schema examples and primitive properties examples from the OpenAPI contract when available. " +
                    "This is equivalent of using @|bold,underline --useRequestBodyExamples|@ @|bold,underline --useSchemaExamples|@ @|bold,underline --usePropertyExamples|@ @|bold,underline --useResponseBodyExamples|@." +
                    "Default: @|bold,underline true|@")
    @Setter
    private Boolean useExamples;

    @CommandLine.Option(names = {"--useRequestBodyExamples"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "When set to @|bold true|@, it will use media type-level request body examples from the OpenAPI contract when available. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean useRequestBodyExamples = true;

    @CommandLine.Option(names = {"--useResponseBodyExamples"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "When set to @|bold true|@, it will use media type-level response examples from the OpenAPI contract when available. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean useResponseBodyExamples = true;

    @CommandLine.Option(names = {"--useSchemaExamples"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "When set to @|bold true|@, it will use examples set at schema level from the OpenAPI contract when available. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean useSchemaExamples = true;

    @CommandLine.Option(names = {"--usePropertyExamples"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "When set to @|bold true|@, it will use primitive property examples from the OpenAPI contract when available. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean usePropertyExamples = true;

    @CommandLine.Option(names = {"--cachePayloads"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "When set to @|bold true|@, it will cache payload examples for same schema name instead of generating new ones for each occurrence. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean cachePayloads = true;

    @CommandLine.Option(names = {"--largeStringsSize"},
            description = "The size of the strings (and derived large numbers, arrays, maps) used by oversized-payload fuzzers like @|bold VeryLargeStringsInFieldsFuzzer|@. Default: @|bold,underline 4096|@ (or @|bold 40000|@ with @|bold --extremePayloads|@)")
    private Integer largeStringsSize;

    @CommandLine.Option(names = {"--randomHeadersNumber"},
            description = "The number of random headers that will be sent by @|bold LargeNumberOfRandomAlphanumericHeadersFuzzer|@ and @|bold LargeNumberOfRandomHeadersFuzzer|@. Default: @|bold,underline 1000|@ (or @|bold 10000|@ with @|bold --extremePayloads|@)")
    private Integer randomHeadersNumber;

    @Setter
    @CommandLine.Option(names = {"--extremePayloads"},
            description = "When set to @|bold true|@, switches oversized-payload fuzzers to extreme container-stressing sizes (40000-char strings/numbers/arrays, 10000 random headers) instead of app-reachable defaults. Explicit @|bold --largeStringsSize|@ or @|bold --randomHeadersNumber|@ values still take precedence. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean extremePayloads;

    @Setter
    @CommandLine.Option(names = {"-L", "--selfReferenceDepth"},
            description = "Max depth for request objects having cyclic dependencies. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int selfReferenceDepth = 2;

    @Setter
    @CommandLine.Option(names = {"--contentType"},
            description = "A custom mime type if the OpenAPI contract/spec uses content type negotiation versioning")
    private String contentType;

    @Setter
    @CommandLine.Option(names = {"--oneOfSelection", "--anyOfSelection"},
            description = "A @|bold name=value|@ list of discriminator names and values that can be use to filter request payloads when objects use oneOf or anyOf definitions" +
                    " which result in multiple payloads for a single endpoint and http method", split = ",")
    Map<String, String> xxxOfSelections;

    @Setter
    @CommandLine.Option(names = {"--rfc7396"},
            description = "When set to @|bold true|@, it will send Content-Type=application/merge-patch+json for PATCH requests. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean rfc7396;

    @Setter
    @CommandLine.Option(names = {"--allowInvalidEnumValues"},
            description = "When set to @|bold true|@, the InvalidValuesInEnumsFieldsFuzzer will expect a 2XX response code instead of 4XX. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean allowInvalidEnumValues;

    @Setter
    @CommandLine.Option(names = {"--allowDifferentCaseEnumValues"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "When set to @|bold true|@, the EnumCaseVariantFieldsFuzzer will expect a 2XX response code instead of 4XX. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean allowDifferentCaseEnumValues;

    @CommandLine.Option(names = {"--checkAllowHeader"},
            description = "When set to @|bold true|@, the XXXHttpMethodsFuzzer will check that the Allow header is provided in response and contains the allowed methods. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean checkAllowHeader;

    @Setter
    @CommandLine.Option(names = {"--strictTypes"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "When set to @|bold true|@, the Type Coercion Fuzzers will expect a 4XX response code instead of allowing both 4XX and 2XX. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean strictTypes = true;

    @Setter
    @CommandLine.Option(names = {"--limitXxxOfCombinations"},
            description = "Max number of anyOf/oneOf combinations. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int limitXxxOfCombinations = 20;

    @Setter
    @CommandLine.Option(names = {"--limitFuzzedFields"},
            description = "Max number of request fields to be fuzzed. Default: @|bold,underline ${DEFAULT-VALUE}|@ which means all fields will be fuzzed")
    private int limitNumberOfFields;

    @CommandLine.Option(names = {"--useDefaults"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "If set to @|bold true|@, it will use default values (if set) when generating examples. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean useDefaults = true;

    @CommandLine.Option(names = {"--resolveXxxOfCombinationForResponses"},
            description = "Deprecated. It has no effect, because responses are validated against all their oneOf/anyOf schemas")
    private boolean resolveXxxOfCombinationForResponses;

    @CommandLine.Option(names = {"--reuseSuccessfulResources"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "When set to @|bold true|@, successful request baselines and correlated resource values are reused in later requests. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean reuseSuccessfulResources = true;

    @Setter
    @CommandLine.Option(names = {"--preseedCollectionGets"}, negatable = true, defaultValue = "true", fallbackValue = "true",
            description = "Before fuzzing, run selected collection GET operations without required parameters to capture existing resource identifiers. The limit is controlled by --maxPreseedCollectionGets. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean preseedCollectionGets = true;

    @CommandLine.Option(names = {"--maxPreseedCollectionGets"}, defaultValue = "20",
            description = "Maximum number of collection GET requests sent by --preseedCollectionGets. Use 0 to send none. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int maxPreseedCollectionGets = 20;

    @Setter
    @CommandLine.Option(names = {"--inferUndocumentedPaths"}, negatable = true, defaultValue = "false", fallbackValue = "true",
            description = "When set to @|bold true|@, runs Wave 5 to infer undocumented partial/ancestor and previous-version paths from the OpenAPI contract, probes them with soft-404 canary filtering, and runs targeted high-confidence security and HTTP fuzzers on confirmed live endpoints. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean inferUndocumentedPaths;

    @Setter
    @CommandLine.Option(names = {"--maxInferredPaths"}, defaultValue = "25",
            description = "Maximum number of inferred undocumented paths probed by --inferUndocumentedPaths. Use 0 to probe none. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private int maxInferredPaths = 25;

    @CommandLine.Option(names = {"--http2PriorKnowledge"},
            description = "If set to @|bold true|@, it will force a http2 connection, without fallback to HTTP 1.X . Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private boolean http2PriorKnowledge;

    @Setter
    @CommandLine.Option(names = {"--seed"},
            description = "The seed to be used for random number generation. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private long seed;

    @Setter
    @CommandLine.Option(names = {"--discriminatorCasing"},
            description = "The casing convention used for discriminator values when no explicit enum or mapping is defined. Supported values: @|bold PascalCase|@, @|bold camelCase|@, @|bold UPPER_SNAKE_CASE|@, @|bold lower_snake_case|@, @|bold kebab-case|@, @|bold UPPERCASE|@, @|bold lowercase|@. Default: @|bold,underline ${DEFAULT-VALUE}|@")
    private String discriminatorCasing = "UPPER_SNAKE_CASE";

    @Setter
    @CommandLine.Option(names = {"--responseStatusField"},
            description = "Dot-separated JSON response field (e.g. @|bold result.providerCode|@) containing the effective HTTP status code (100-599) when an API wraps errors inside HTTP 200 envelopes. For non-HTTP vendor codes or custom wire statuses, configure @|bold responseStatusMapping:|@ in @|bold cats.yml|@.")
    private String responseStatusField;

    /**
     * Rejects a negative preseed request budget before fuzzing begins.
     *
     * @param spec command specification used to produce a CLI usage error
     */
    public void validatePreseedCollectionGets(CommandLine.Model.CommandSpec spec) {
        if (maxPreseedCollectionGets < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--maxPreseedCollectionGets must be 0 or greater");
        }
    }

    /**
     * Rejects a negative inferred-path budget before fuzzing begins.
     *
     * @param spec command specification used to produce a CLI usage error
     */
    public void validateMaxInferredPaths(CommandLine.Model.CommandSpec spec) {
        if (maxInferredPaths < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--maxInferredPaths must be 0 or greater");
        }
    }

    /**
     * Rejects an unsupported combinatorial interaction strength before fuzzing begins.
     *
     * @param spec command specification used to produce a CLI usage error
     */
    public void validateInteractionStrength(CommandLine.Model.CommandSpec spec) {
        if (interactionStrength < 2 || interactionStrength > 3) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--interactionStrength must be 2 or 3");
        }
    }

    /**
     * Rejects non-positive large string sizes or negative random header counts before fuzzing begins.
     *
     * @param spec command specification used to produce a CLI usage error
     */
    public void validatePayloadSizes(CommandLine.Model.CommandSpec spec) {
        if (largeStringsSize != null && largeStringsSize <= 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--largeStringsSize must be greater than 0");
        }
        if (randomHeadersNumber != null && randomHeadersNumber < 0) {
            throw new CommandLine.ParameterException(spec.commandLine(), "--randomHeadersNumber must be 0 or greater");
        }
    }

    /**
     * Returns the effective large string size: explicit {@code --largeStringsSize}, or {@value #EXTREME_LARGE_STRINGS_SIZE}
     * when {@code --extremePayloads} is enabled, or {@value #DEFAULT_LARGE_STRINGS_SIZE} by default.
     *
     * @return the effective large string size in characters
     */
    public int getLargeStringsSize() {
        if (largeStringsSize != null) {
            return largeStringsSize;
        }
        return extremePayloads ? EXTREME_LARGE_STRINGS_SIZE : DEFAULT_LARGE_STRINGS_SIZE;
    }

    /**
     * Returns the effective large Unicode string size for URL path/query parameters so percent-encoded
     * payloads stay below typical HTTP server 8 KB request-line limits in default mode.
     *
     * @return the effective URL Unicode string size in characters
     */
    public int getLargeUnicodeUrlStringsSize() {
        if (largeStringsSize != null) {
            return largeStringsSize;
        }
        return extremePayloads ? EXTREME_LARGE_STRINGS_SIZE : DEFAULT_URL_UNICODE_STRINGS_SIZE;
    }

    /**
     * Returns the effective digit count for very large integer/decimal fuzzers. In default mode,
     * {@value #DEFAULT_LARGE_NUMBERS_SIZE} digits overflows int64/DECIMAL(38)/IEEE-754 double while staying below
     * Jackson's 1000-digit parser ceiling so values reach application code.
     *
     * @return the effective large number digit count
     */
    public int getLargeNumbersSize() {
        if (largeStringsSize != null) {
            return largeStringsSize;
        }
        return extremePayloads ? EXTREME_LARGE_STRINGS_SIZE : DEFAULT_LARGE_NUMBERS_SIZE;
    }

    /**
     * Returns the fallback array element count used when an array schema has no {@code maxItems}.
     *
     * @return the effective unconstrained overflow array item count
     */
    public int getOverflowArraySize() {
        if (largeStringsSize != null) {
            return largeStringsSize;
        }
        return extremePayloads ? EXTREME_LARGE_STRINGS_SIZE : DEFAULT_OVERFLOW_ARRAY_SIZE;
    }

    /**
     * Returns the serialized byte ceiling for unconstrained overflow arrays so default payloads pass
     * common 100 KB body parsers (e.g. Express) and reach application logic.
     *
     * @return the effective byte cap for unconstrained overflow arrays
     */
    public int getOverflowArrayMaxBytes() {
        if (largeStringsSize != null || extremePayloads) {
            return CatsUtil.MAX_ARRAY_LENGTH;
        }
        return DEFAULT_OVERFLOW_ARRAY_MAX_BYTES;
    }

    /**
     * Returns the fallback entry count (before {@code + 10}) used when a map schema has no {@code maxProperties}.
     *
     * @return the effective unconstrained overflow map base entry count
     */
    public int getOverflowMapSize() {
        if (largeStringsSize != null) {
            return largeStringsSize / 4;
        }
        return extremePayloads ? EXTREME_LARGE_STRINGS_SIZE / 4 : DEFAULT_OVERFLOW_MAP_SIZE;
    }

    /**
     * Returns the effective number of extra random headers: explicit {@code --randomHeadersNumber},
     * or {@value #EXTREME_RANDOM_HEADERS_NUMBER} when {@code --extremePayloads} is enabled,
     * or {@value #DEFAULT_RANDOM_HEADERS_NUMBER} by default.
     *
     * @return the effective random header count
     */
    public int getRandomHeadersNumber() {
        if (randomHeadersNumber != null) {
            return randomHeadersNumber;
        }
        return extremePayloads ? EXTREME_RANDOM_HEADERS_NUMBER : DEFAULT_RANDOM_HEADERS_NUMBER;
    }

    /**
     * Checks if the payload matches any of the supplied --oneOfSelection or --anyOfSelection argument
     *
     * @param payload the request payload
     * @return true if payload matches on the arguments, false otherwise
     */
    public boolean matchesXxxSelection(String payload) {
        if (xxxOfSelections != null && !xxxOfSelections.isEmpty()) {
            return xxxOfSelections.entrySet().stream().allMatch(entry -> {
                String normalizedKey = FieldCorrelationEvaluator.normalizeFieldPath(entry.getKey());
                String valueFromPayload = String.valueOf(JsonUtils.getVariableFromJson(payload, normalizedKey));
                return JsonUtils.isNotSet(valueFromPayload) || valueFromPayload.equalsIgnoreCase(entry.getValue());
            });
        }
        return true;
    }

    /**
     * Gets the supplied content type of "application/json" and "application/x-www-form-urlencoded" if not supplied.
     *
     * @return the --contentType argument if supplied, or a default list otherwise.
     */
    public List<String> getContentType() {
        if (contentType == null) {
            return List.of(JsonUtils.JSON_WILDCARD, "application/x-www-form-urlencoded",
                    "application/xml", "text/xml", "application/.*\\+xml",
                    "application/yaml", "application/x-yaml", "text/yaml", "text/x-yaml", "application/.*\\+yaml",
                    "text/plain", "application/x-ndjson", "application/ndjson",
                    "application/octet-stream");
        }
        return List.of(contentType);
    }

    /**
     * Returns the supplied --contentType or "application/json" if not supplied.
     *
     * @return supplied --contentType or "application/json" if not supplied
     */
    public String getDefaultContentType() {
        return Optional.ofNullable(contentType).orElse("application/json");
    }

    /**
     * Returns {@code true} when an explicit {@code --contentType} was supplied by the user.
     *
     * @return {@code true} if {@code --contentType} was explicitly configured
     */
    public boolean isCustomContentTypeSupplied() {
        return contentType != null && !contentType.isBlank();
    }

    /**
     * Resolves an example flag by returning the global {@code --useExamples} override when set,
     * or the specific flag value otherwise.
     *
     * @param specificFlag the flag for a specific examples category
     * @return the resolved boolean value
     */
    private boolean resolveFlag(boolean specificFlag) {
        return useExamples != null ? useExamples : specificFlag;
    }

    /**
     * Returns if usage of request body examples is enabled. This applies for examples set at media-type level in the requestBody: element.
     *
     * @return true if usage of request body examples is enabled, false otherwise
     */
    public boolean isUseRequestBodyExamples() {
        return resolveFlag(useRequestBodyExamples);
    }

    /**
     * Returns if usage of response body examples is enabled. This applies for examples set at media-type level in the responses: element.
     *
     * @return true if usage of response body examples is enabled, false otherwise
     */
    public boolean isUseResponseBodyExamples() {
        return resolveFlag(useResponseBodyExamples);
    }

    /**
     * Returns if usage of schema examples is enabled. This applies for examples set at schema level in the components: element or inline schemas.
     *
     * @return true if usage of schema examples is enabled, false otherwise
     */
    public boolean isUseSchemaExamples() {
        return resolveFlag(useSchemaExamples);
    }

    /**
     * Returns if usage of property examples is enabled. This applies only for primitive types for examples set at property level in each schema definition.
     *
     * @return true if usage of property examples is enabled, false otherwise
     */
    public boolean isUsePropertyExamples() {
        return resolveFlag(usePropertyExamples);
    }

    /**
     * Returns an instance of {@link ExamplesFlags} that contains the flags for examples usage.
     *
     * @return an instance of {@link ExamplesFlags} with the current settings
     */
    public ExamplesFlags examplesFlags() {
        return new ExamplesFlags(this.isUseResponseBodyExamples(), this.isUseRequestBodyExamples(), this.isUseSchemaExamples(), this.isUsePropertyExamples());
    }

    /**
     * Returns the strategy used by services to handle trimming.
     *
     * @return true if the strategy is TRIM_AND_VALIDATE, false if it is VALIDATE_AND_TRIM
     */
    public boolean isSanitizeFirst() {
        return sanitizationStrategy == SanitizationStrategy.SANITIZE_AND_VALIDATE;
    }

    /**
     * The possible strategies used by services to handle trimming.
     */
    public enum TrimmingStrategy {
        /**
         * Services will first validate then trim.
         */
        VALIDATE_AND_TRIM,
        /**
         * Services will first trim then validate. This is default.
         */
        TRIM_AND_VALIDATE
    }

    /**
     * The possible strategies used by services to handle sanitization.
     */
    public enum SanitizationStrategy {
        /**
         * Services will first validate and then sanitize.
         */
        VALIDATE_AND_SANITIZE,

        /**
         * Services will first sanitize and then validate. This is default.
         */
        SANITIZE_AND_VALIDATE
    }

    public record ExamplesFlags(boolean useResponseBodyExamples, boolean useRequestBodyExamples,
                                boolean useSchemaExamples, boolean usePropertyExamples) {
    }
}
