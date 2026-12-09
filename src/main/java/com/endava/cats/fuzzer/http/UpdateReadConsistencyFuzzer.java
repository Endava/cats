package com.endava.cats.fuzzer.http;

import com.endava.cats.annotations.HttpFuzzer;
import com.endava.cats.annotations.SecondPhaseFuzzer;
import com.endava.cats.args.ApiArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.executor.SimpleExecutor;
import com.endava.cats.fuzzer.executor.SimpleExecutorContext;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.http.ResponseCodeFamily;
import com.endava.cats.http.ResponseCodeFamilyPredefined;
import com.endava.cats.pool.RuntimeResourcePool;
import com.endava.cats.pool.VolatileFieldRegistry;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory.Reason;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.ConsoleUtils;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import io.swagger.v3.oas.models.media.Schema;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Reads back a resource created and updated in this run, comparing only present, writable primitive fields.
 * Mismatches are warnings because another fuzzer may have changed the resource between the update and the read.
 */
@HttpFuzzer
@SecondPhaseFuzzer
@Singleton
public class UpdateReadConsistencyFuzzer implements Fuzzer {
    private static final int MAX_SCHEMA_DEPTH = 4;
    private final PrettyLogger logger = PrettyLoggerFactory.getLogger(UpdateReadConsistencyFuzzer.class);
    private final RuntimeResourcePool pool;
    private final ApiArguments arguments;
    private final FilterArguments filterArguments;
    private final SimpleExecutor executor;
    private final TestCaseListener listener;
    private final VolatileFieldRegistry volatileFieldRegistry;

    /** Creates a read-back check with an isolated volatile-field registry. */
    public UpdateReadConsistencyFuzzer(RuntimeResourcePool pool, ApiArguments arguments, FilterArguments filterArguments,
                                       SimpleExecutor executor, TestCaseListener listener) {
        this(pool, arguments, filterArguments, executor, listener, new VolatileFieldRegistry());
    }

    /** Creates a read-back check using the successful exchanges retained for this run. */
    @Inject
    public UpdateReadConsistencyFuzzer(RuntimeResourcePool pool, ApiArguments arguments, FilterArguments filterArguments,
                                       SimpleExecutor executor, TestCaseListener listener,
                                       VolatileFieldRegistry volatileFieldRegistry) {
        this.pool = pool;
        this.arguments = arguments;
        this.filterArguments = filterArguments;
        this.executor = executor;
        this.listener = listener;
        this.volatileFieldRegistry = volatileFieldRegistry;
    }

    @Override
    public void fuzz(FuzzingData data) {
        if (!hasInScopeItemReadAndWritableSchema(data)) {
            logger.skip("Update/read check needs an in-scope item GET and request schema on {} {}", data.getMethod(), data.getPath());
            return;
        }
        Optional<ObservedHttpTarget.OwnedWrite> update =
                ObservedHttpTarget.latestOwnedWrite(pool, arguments, data.getPath(), data.getMethod());
        if (update.isEmpty()) {
            logger.skip("No successful {} to a resource created by POST 201 Location was observed for {}",
                    data.getMethod(), data.getPath());
            return;
        }
        ObservedHttpTarget.OwnedWrite observed = update.get();
        executor.execute(SimpleExecutorContext.builder().fuzzer(this).logger(logger).fuzzingData(data)
                .httpMethod(HttpMethod.GET).path(observed.path()).payload("{}")
                .replaceRefData(false).replaceUrlParams(false)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .scenario("Read a resource created and updated in this run, checking its persisted fields")
                .responseProcessor((response, context) -> checkResponse(response, context, observed.path(), observed.body()))
                .build());
    }

    private boolean hasInScopeItemReadAndWritableSchema(FuzzingData data) {
        return (data.getMethod() == HttpMethod.PUT || data.getMethod() == HttpMethod.PATCH) &&
                data.getPathItem() != null && data.getPathItem().getGet() != null && data.getReqSchema() != null &&
                filterArguments.isHttpMethodSupplied(HttpMethod.GET);
    }

    private void checkResponse(CatsResponse response, FuzzingData data, String targetPath, String requestBody) {
        if (response.getResponseCode() == 404 || response.getResponseCode() == 410) {
            listener.reportResultInfo(logger, data, "Updated resource no longer available for read (status {})", response.responseCodeAsString());
            return;
        }
        if (!isCompleteSuccessfulJson(response)) {
            listener.reportResult(logger, data, response, ResponseCodeFamilyPredefined.TWOXX, false);
            return;
        }
        JsonElement before = JsonUtils.parseAsJsonElement(requestBody);
        JsonElement after = JsonUtils.parseAsJsonElement(response.getBody());
        if (!before.isJsonObject() || !after.isJsonObject()) {
            listener.reportResultInfo(logger, data, "Update/read comparison not possible for a non-object response");
            return;
        }
        reportComparedFields(data, targetPath, before.getAsJsonObject(), after.getAsJsonObject(), response.getBody());
    }

    private boolean isCompleteSuccessfulJson(CatsResponse response) {
        return ResponseCodeFamily.is2xxCode(response.getResponseCode()) &&
                !response.isBodyTruncated() && JsonUtils.isValidJson(response.getBody());
    }

    /** Compares only fields that may be both written and returned; absent fields prove nothing about persistence. */
    @SuppressWarnings("rawtypes")
    private void reportComparedFields(FuzzingData data, String targetPath, JsonObject sent, JsonObject returned,
                                      String rawAfterBody) {
        String opPath = data.getPath();
        List<Map.Entry<String, Schema>> comparable = requestProperties(data).entrySet().stream()
                .filter(entry -> isComparableWritableField(opPath, entry, sent, returned))
                .toList();
        List<String> mismatched = comparable.stream()
                .filter(entry -> !samePrimitiveValue(sent.get(entry.getKey()).getAsJsonPrimitive(),
                        returned.get(entry.getKey()).getAsJsonPrimitive(), entry.getValue()))
                .map(Map.Entry::getKey)
                .toList();
        boolean needsProbe = !mismatched.isEmpty() && mismatched.stream().anyMatch(
                f -> !volatileFieldRegistry.isLearnedStable(opPath, VolatileFieldRegistry.appendObjectKey("$", f)));
        if (needsProbe) {
            volatileFieldRegistry.probe(opPath, rawAfterBody, () -> replayGet(data, targetPath));
        }
        List<String> ignoredVolatile = mismatched.stream()
                .filter(f -> volatileFieldRegistry.isWriteVolatile(
                        opPath, VolatileFieldRegistry.appendObjectKey("$", f)))
                .toList();
        List<String> remaining = mismatched.stream()
                .filter(f -> !volatileFieldRegistry.isWriteVolatile(
                        opPath, VolatileFieldRegistry.appendObjectKey("$", f)))
                .toList();
        emitComparisonVerdict(data, comparable.size() - ignoredVolatile.size(), remaining, ignoredVolatile);
    }

    private void emitComparisonVerdict(FuzzingData data, int compared, List<String> mismatched,
                                       List<String> ignoredVolatile) {
        if (!mismatched.isEmpty()) {
            String suffix = ignoredVolatile.isEmpty() ? ""
                    : " (ignored volatile fields: %s)".formatted(String.join(", ", ignoredVolatile));
            listener.reportResultWarn(logger, data, Reason.UPDATE_READ_INCONSISTENCY.value(),
                    "Fields sent in a successful update differ from a subsequent read: {}. Another fuzzer may have modified the resource in between" + suffix,
                    mismatched);
        } else if (compared > 0 && !ignoredVolatile.isEmpty()) {
            listener.reportResultInfo(logger, data,
                    "Compared {} fields from a successful update with a later read (ignored volatile fields: {})",
                    compared, String.join(", ", ignoredVolatile));
        } else if (compared > 0) {
            listener.reportResultInfo(logger, data, "Compared {} fields from a successful update with a later read", compared);
        } else {
            listener.reportResultInfo(logger, data, "No comparable writable fields were present in the read response");
        }
    }

    private CatsResponse replayGet(FuzzingData data, String targetPath) {
        return executor.replay(SimpleExecutorContext.builder().fuzzer(this).logger(logger).fuzzingData(data)
                .httpMethod(HttpMethod.GET).path(targetPath).payload("{}")
                .replaceRefData(false).replaceUrlParams(false)
                .expectedResponseCode(ResponseCodeFamilyPredefined.TWOXX)
                .scenario("Probe GET volatility during update/read consistency check")
                .build());
    }

    /** Resolves direct and composed (allOf/oneOf/anyOf) request schemas before choosing comparable fields. */
    static Map<String, Schema> requestProperties(FuzzingData data) {
        Map<String, Schema> properties = new LinkedHashMap<>();
        Set<Schema<?>> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        collectProperties(data.getReqSchema(), Optional.ofNullable(data.getSchemaMap()).orElse(Map.of()), 0, visited, properties);
        if (data.getRequestPropertyTypes() != null) {
            data.getRequestPropertyTypes().forEach((key, schema) -> {
                if (key != null && !key.isBlank() && !key.contains("#") && schema != null) {
                    properties.putIfAbsent(key, schema);
                }
            });
        }
        return properties;
    }

    static void collectProperties(Schema<?> schema, Map<String, Schema> schemaMap, int depth,
                                  Set<Schema<?>> visited, Map<String, Schema> properties) {
        Schema<?> resolved = CatsModelUtils.resolveSchema(schema, schemaMap);
        if (resolved == null || depth > MAX_SCHEMA_DEPTH || !visited.add(resolved)) {
            return;
        }
        try {
            if (resolved.getProperties() != null) {
                resolved.getProperties().forEach((name, propSchema) -> {
                    Schema<?> resolvedProp = CatsModelUtils.resolveSchema(propSchema, schemaMap);
                    if (resolvedProp != null) {
                        properties.putIfAbsent(name, resolvedProp);
                    }
                });
            }
            for (Schema<?> subSchema : CatsModelUtils.getComposedSchemas(resolved)) {
                collectProperties(subSchema, schemaMap, depth + 1, visited, properties);
            }
        } finally {
            visited.remove(resolved);
        }
    }

    static boolean samePrimitiveValue(JsonPrimitive sent, JsonPrimitive returned, Schema<?> propertySchema) {
        if (sent.equals(returned)) {
            return true;
        }
        String sentStr = sent.getAsString().trim();
        String returnedStr = returned.getAsString().trim();
        if (sentStr.equalsIgnoreCase(returnedStr)) {
            return true;
        }
        boolean numericSchema = propertySchema != null &&
                (CatsModelUtils.isNumberSchema(propertySchema) ||
                        CatsModelUtils.isIntegerSchema(propertySchema));
        if (sent.isNumber() || returned.isNumber() || numericSchema) {
            try {
                if (new BigDecimal(sentStr).compareTo(new BigDecimal(returnedStr)) == 0) {
                    return true;
                }
            } catch (NumberFormatException _) {
                // not a number
            }
        }
        try {
            return OffsetDateTime.parse(sentStr).toInstant()
                    .equals(OffsetDateTime.parse(returnedStr).toInstant());
        } catch (DateTimeParseException _) {
            return false;
        }
    }

    /** Ignores readOnly/writeOnly, volatile, server-generated, missing, and non-primitive fields rather than assuming they were persisted. */
    @SuppressWarnings("rawtypes")
    private boolean isComparableWritableField(String opPath, Map.Entry<String, Schema> property,
                                              JsonObject sent, JsonObject returned) {
        String name = property.getKey();
        String jsonPath = VolatileFieldRegistry.appendObjectKey("$", name);
        return property.getValue() != null && !Boolean.TRUE.equals(property.getValue().getReadOnly()) &&
                !Boolean.TRUE.equals(property.getValue().getWriteOnly()) &&
                !volatileFieldRegistry.isWriteVolatile(opPath, jsonPath) &&
                !volatileFieldRegistry.isServerGenerated(opPath, jsonPath) &&
                sent.has(name) && returned.has(name) &&
                sent.get(name).isJsonPrimitive() && returned.get(name).isJsonPrimitive();
    }

    @Override
    public List<HttpMethod> skipForHttpMethods() {
        return List.of(HttpMethod.GET, HttpMethod.POST, HttpMethod.DELETE, HttpMethod.HEAD, HttpMethod.TRACE);
    }

    @Override
    public String description() {
        return "read back a created resource after a successful update and warn on differences in comparable writable fields";
    }

    @Override
    public String toString() {
        return ConsoleUtils.sanitizeFuzzerName(getClass().getSimpleName());
    }
}
