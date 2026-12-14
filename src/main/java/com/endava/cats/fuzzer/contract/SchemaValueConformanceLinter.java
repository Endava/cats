package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.fuzzer.contract.util.ExampleValueValidator;
import com.endava.cats.fuzzer.contract.util.ExampleValueValidator.Direction;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.ContentTypeUtils;
import com.endava.cats.util.OpenApiUtils;
import com.fasterxml.jackson.databind.JsonNode;
import io.swagger.v3.core.util.Json;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.examples.Example;
import io.swagger.v3.oas.models.headers.Header;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import io.swagger.v3.oas.models.responses.ApiResponse;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.time.temporal.TemporalAccessor;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Detects schema, parameter, header, and media-type {@code default}/{@code example}/{@code examples} values
 * that violate the schema declaring them: type, format, length, range, multipleOf, pattern, required properties,
 * additionalProperties, item count/uniqueness, composed schemas ({@code allOf}/{@code oneOf}/{@code anyOf} and
 * {@code discriminator}), {@code const}, and nested values.
 * <p>
 * Invalid defaults are reported as errors as they are materialized by servers and code generators.
 * Invalid examples are reported as warnings. Top-level schema enum membership is intentionally not checked here
 * as it is already covered by {@link ContradictorySchemaConstraintsLinter}.
 */
@Linter
@Singleton
public class SchemaValueConformanceLinter extends BaseLinter {
    private static final int MAX_VALUE_LENGTH = 60;

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    @SuppressWarnings("rawtypes")
    private record ValidationContext(OpenAPI openAPI, Map<String, Schema> componentSchemas,
                                     Map<String, Example> componentExamples, ExampleValueValidator validator) {
    }

    private record ValidationTarget(String location, Schema<?> schema, Direction direction, boolean checkTopLevelEnum) {
    }

    /**
     * Creates a new SchemaValueConformanceLinter instance.
     *
     * @param tcl the test case listener
     */
    public SchemaValueConformanceLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    @SuppressWarnings("rawtypes")
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check that default and example values conform to the type, format, length, range, pattern and item constraints of their own schema");
        testCaseListener.addExpectedResult(log, "Every default and example value must be valid against the schema declaring it");
        super.addDefaultsForPathAgnosticFuzzers();

        OpenAPI openAPI = data.getOpenApi();
        if (openAPI == null) {
            testCaseListener.skipTest(log, "OpenAPI specification not available");
            return;
        }

        Map<String, Schema> componentSchemas = OpenApiUtils.getComponentSchemas(openAPI);
        ValidationContext ctx = new ValidationContext(
                openAPI, componentSchemas, OpenApiUtils.getExamples(openAPI), new ExampleValueValidator(componentSchemas));
        Set<String> invalidDefaults = new LinkedHashSet<>();
        Set<String> invalidExamples = new LinkedHashSet<>();

        SchemaWalker.walk(openAPI, (loc, schema) ->
                checkSchemaValues("Schema '%s'".formatted(loc.fqn()), schema, ctx.validator(), invalidDefaults, invalidExamples));
        checkOperationExamples(ctx, invalidExamples);

        reportResults(data, invalidDefaults, invalidExamples);
    }

    private void reportResults(FuzzingData data, Set<String> invalidDefaults, Set<String> invalidExamples) {
        if (!invalidDefaults.isEmpty()) {
            List<String> all = new ArrayList<>(invalidDefaults);
            all.addAll(invalidExamples);
            testCaseListener.reportResultError(log, data, "Default values not conforming to their schema found", String.join("\n", all));
        } else if (!invalidExamples.isEmpty()) {
            testCaseListener.reportResultWarn(log, data, "Example values not conforming to their schema found", String.join("\n", invalidExamples));
        } else {
            testCaseListener.reportResultInfo(log, data, "All default and example values conform to their schemas");
        }
    }

    private static void checkSchemaValues(String location, Schema<?> schema, ExampleValueValidator validator,
                                          Set<String> invalidDefaults, Set<String> invalidExamples) {
        if (schema == null) {
            return;
        }
        ValidationTarget target = new ValidationTarget(location, schema, Direction.SCHEMA, false);
        collectViolations(target, "default", schema.getDefault(), validator, invalidDefaults);
        collectViolations(target, "example", schema.getExample(), validator, invalidExamples);
        if (schema.getExamples() != null) {
            schema.getExamples().forEach(example -> collectViolations(target, "example", example, validator, invalidExamples));
        }
    }

    private static void checkOperationExamples(ValidationContext ctx, Set<String> invalidExamples) {
        if (ctx.openAPI().getPaths() == null) {
            return;
        }
        for (Map.Entry<String, PathItem> pathEntry : ctx.openAPI().getPaths().entrySet()) {
            PathItem pathItem = pathEntry.getValue();
            if (pathItem == null) {
                continue;
            }
            for (Map.Entry<PathItem.HttpMethod, Operation> opEntry : pathItem.readOperationsMap().entrySet()) {
                String opLabel = "%s %s".formatted(opEntry.getKey(), pathEntry.getKey());
                checkParameters(ctx, pathItem, opEntry.getValue(), opLabel, invalidExamples);
                checkRequestBody(ctx, opEntry.getValue(), opLabel, invalidExamples);
                checkResponses(ctx, opEntry.getValue(), opLabel, invalidExamples);
            }
        }
    }

    private static void checkParameters(ValidationContext ctx, PathItem pathItem, Operation operation,
                                        String opLabel, Set<String> invalidExamples) {
        for (Parameter parameter : OpenApiUtils.collectPathAndOperationParameters(pathItem, operation, ctx.openAPI())) {
            String location = "Parameter '%s' (in: %s) of %s".formatted(parameter.getName(), parameter.getIn(), opLabel);
            if (parameter.getContent() != null) {
                checkContentExamples(location, parameter.getContent(), Direction.REQUEST, ctx, invalidExamples);
            }
            Schema<?> parameterSchema = CatsModelUtils.resolveSchema(parameter.getSchema(), ctx.componentSchemas());
            if (parameterSchema == null) {
                continue;
            }
            ValidationTarget target = new ValidationTarget(location, parameterSchema, Direction.REQUEST, true);
            if (!isSerializedArrayExample(parameter.getExample(), parameterSchema)) {
                collectViolations(target, "example", parameter.getExample(), ctx.validator(), invalidExamples);
            }
            checkNamedExamples(target, parameter.getExamples(), true, ctx, invalidExamples);
        }
    }

    private static void checkRequestBody(ValidationContext ctx, Operation operation, String opLabel, Set<String> invalidExamples) {
        RequestBody body = OpenApiUtils.resolveRequestBody(operation.getRequestBody(), ctx.openAPI());
        if (body == null || body.getContent() == null) {
            return;
        }
        checkContentExamples("Request body of " + opLabel, body.getContent(), Direction.REQUEST, ctx, invalidExamples);
    }

    private static void checkResponses(ValidationContext ctx, Operation operation, String opLabel, Set<String> invalidExamples) {
        if (operation.getResponses() == null) {
            return;
        }
        for (Map.Entry<String, ApiResponse> respEntry : operation.getResponses().entrySet()) {
            ApiResponse response = OpenApiUtils.resolveApiResponse(respEntry.getValue(), ctx.openAPI());
            if (response == null) {
                continue;
            }
            String respLabel = "Response '%s' of %s".formatted(respEntry.getKey(), opLabel);
            if (response.getContent() != null) {
                checkContentExamples(respLabel, response.getContent(), Direction.RESPONSE, ctx, invalidExamples);
            }
            checkResponseHeaders(respLabel, response.getHeaders(), ctx, invalidExamples);
        }
    }

    private static void checkContentExamples(String baseLocation, Content content, Direction direction,
                                             ValidationContext ctx, Set<String> invalidExamples) {
        content.forEach((mediaKey, mediaType) -> checkMediaTypeExamples(baseLocation, mediaKey, mediaType, direction, ctx, invalidExamples));
    }

    private static void checkMediaTypeExamples(String baseLocation, String mediaKey, MediaType mediaType,
                                               Direction direction, ValidationContext ctx, Set<String> invalidExamples) {
        if (mediaType == null || mediaType.getSchema() == null) {
            return;
        }
        Schema<?> resolvedSchema = CatsModelUtils.resolveSchema(mediaType.getSchema(), ctx.componentSchemas());
        if (!isValidatableMediaType(mediaKey, resolvedSchema)) {
            return;
        }
        String location = "%s (%s)".formatted(baseLocation, mediaKey);
        ValidationTarget target = new ValidationTarget(location, mediaType.getSchema(), direction, true);
        collectViolations(target, "example", mediaType.getExample(), ctx.validator(), invalidExamples);
        checkNamedExamples(target, mediaType.getExamples(), false, ctx, invalidExamples);
    }

    private static void checkResponseHeaders(String respLabel, Map<String, Header> headers,
                                             ValidationContext ctx, Set<String> invalidExamples) {
        if (headers == null) {
            return;
        }
        headers.forEach((headerName, rawHeader) -> checkResponseHeader(respLabel, headerName, rawHeader, ctx, invalidExamples));
    }

    private static void checkResponseHeader(String respLabel, String headerName, Header rawHeader,
                                            ValidationContext ctx, Set<String> invalidExamples) {
        Header header = resolveHeader(rawHeader, ctx.openAPI());
        if (header == null || header.getSchema() == null) {
            return;
        }
        Schema<?> headerSchema = CatsModelUtils.resolveSchema(header.getSchema(), ctx.componentSchemas());
        if (headerSchema == null) {
            return;
        }
        String location = "Header '%s' of %s".formatted(headerName, respLabel);
        ValidationTarget target = new ValidationTarget(location, headerSchema, Direction.RESPONSE, true);
        if (!isSerializedArrayExample(header.getExample(), headerSchema)) {
            collectViolations(target, "example", header.getExample(), ctx.validator(), invalidExamples);
        }
        checkNamedExamples(target, header.getExamples(), true, ctx, invalidExamples);
    }

    private static void checkNamedExamples(ValidationTarget target, Map<String, Example> examples,
                                           boolean skipSerializedArray, ValidationContext ctx, Set<String> invalidExamples) {
        if (examples == null || examples.isEmpty()) {
            return;
        }
        examples.forEach((exampleName, rawExample) ->
                checkNamedExample(target, exampleName, rawExample, skipSerializedArray, ctx, invalidExamples));
    }

    private static void checkNamedExample(ValidationTarget target, String exampleName, Example rawExample,
                                          boolean skipSerializedArray, ValidationContext ctx, Set<String> invalidExamples) {
        Example example = resolveExample(rawExample, ctx.componentExamples());
        if (example == null || example.getValue() == null) {
            return;
        }
        if (skipSerializedArray && isSerializedArrayExample(example.getValue(), target.schema())) {
            return;
        }
        collectViolations(target, "example '%s'".formatted(exampleName), example.getValue(),
                ctx.validator(), invalidExamples);
    }

    private static Example resolveExample(Example example, Map<String, Example> componentExamples) {
        if (example == null) {
            return null;
        }
        if (StringUtils.isNotBlank(example.get$ref())) {
            return componentExamples.get(CatsModelUtils.getSimpleRef(example.get$ref()));
        }
        return example;
    }

    private static Header resolveHeader(Header header, OpenAPI openAPI) {
        if (header == null) {
            return null;
        }
        if (StringUtils.isNotBlank(header.get$ref())
                && openAPI.getComponents() != null && openAPI.getComponents().getHeaders() != null) {
            return openAPI.getComponents().getHeaders().get(CatsModelUtils.getSimpleRef(header.get$ref()));
        }
        return header;
    }

    private static boolean isValidatableMediaType(String mediaType, Schema<?> resolvedSchema) {
        if (StringUtils.isBlank(mediaType) || (resolvedSchema != null && CatsModelUtils.isBinarySchema(resolvedSchema))) {
            return false;
        }
        String lower = mediaType.trim().toLowerCase(Locale.ROOT);
        if (ContentTypeUtils.isPlainJsonOrWildcard(lower) || lower.contains("+json")) {
            return true;
        }
        return lower.startsWith("text/plain") && resolvedSchema != null && CatsModelUtils.isStringSchema(resolvedSchema);
    }

    /**
     * Array parameters are often documented using their serialized form, e.g. {@code example: "a,b"}.
     */
    private static boolean isSerializedArrayExample(Object example, Schema<?> parameterSchema) {
        return example instanceof String && CatsModelUtils.isArraySchema(parameterSchema);
    }

    private static void collectViolations(ValidationTarget target, String kind, Object value,
                                          ExampleValueValidator validator, Set<String> sink) {
        JsonNode node = toJsonNode(value);
        if (node == null) {
            return;
        }
        List<String> problems = validator.validate(node, target.schema(), target.direction(), target.checkTopLevelEnum());
        problems.forEach(problem -> sink.add("%s %s %s: %s".formatted(target.location(), kind,
                StringUtils.abbreviate(node.toString(), MAX_VALUE_LENGTH), problem)));
    }

    /**
     * Values already converted by the OpenAPI parser into dates, UUIDs or bytes were validated during parsing.
     */
    private static JsonNode toJsonNode(Object value) {
        if (value == null || value instanceof Date || value instanceof TemporalAccessor || value instanceof UUID || value instanceof byte[]) {
            return null;
        }
        if (value instanceof JsonNode jsonNode) {
            return jsonNode;
        }
        return Json.mapper().valueToTree(value);
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "schema-value-conformance-linter";
    }

    @Override
    public String description() {
        return "detects default and example values that violate the type, format, length, range, pattern or item constraints of their own schema";
    }
}
