package com.endava.cats.util;

import io.swagger.models.Operation;
import io.swagger.models.Path;
import io.swagger.models.Swagger;
import io.swagger.models.parameters.Parameter;
import io.swagger.models.parameters.RefParameter;
import io.swagger.models.parameters.SerializableParameter;
import io.swagger.parser.util.SwaggerDeserializationResult;
import io.swagger.v3.parser.converter.SwaggerConverter;
import io.swagger.v3.parser.core.models.SwaggerParseResult;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

final class FormAwareSwaggerConverter extends SwaggerConverter {
    private static final String FORM_URLENCODED = "application/x-www-form-urlencoded";

    @Override
    public SwaggerParseResult convert(SwaggerDeserializationResult parseResult) {
        if (parseResult != null && parseResult.getSwagger() != null) {
            defaultPlainFormDataConsumes(parseResult.getSwagger());
        }
        return super.convert(parseResult);
    }

    private static void defaultPlainFormDataConsumes(Swagger swagger) {
        if (!CatsUtil.isEmpty(swagger.getConsumes()) || swagger.getPaths() == null) {
            return;
        }
        Map<String, Parameter> globalParams =
                Optional.ofNullable(swagger.getParameters()).orElseGet(Collections::emptyMap);
        swagger.getPaths().values().stream()
                .filter(Objects::nonNull)
                .forEach(path -> applyDefaultFormConsumes(path, globalParams));
    }

    private static void applyDefaultFormConsumes(Path path, Map<String, Parameter> globalParams) {
        List<Parameter> pathParams = Optional.ofNullable(path.getParameters()).orElseGet(Collections::emptyList);
        Optional.ofNullable(path.getOperations()).orElseGet(Collections::emptyList).stream()
                .filter(op -> op != null && CatsUtil.isEmpty(op.getConsumes()))
                .filter(op -> hasOnlyNonFileFormData(op, pathParams, globalParams))
                .forEach(op -> op.setConsumes(new ArrayList<>(List.of(FORM_URLENCODED))));
    }

    private static boolean hasOnlyNonFileFormData(Operation op, List<Parameter> pathParams,
                                                  Map<String, Parameter> globalParams) {
        List<Parameter> opParams = Optional.ofNullable(op.getParameters()).orElseGet(Collections::emptyList);
        List<Parameter> formParams = Stream.concat(pathParams.stream(), opParams.stream())
                .filter(Objects::nonNull)
                .map(param -> resolveV2Parameter(param, globalParams))
                .filter(param -> param != null && "formData".equals(param.getIn()))
                .toList();
        return !formParams.isEmpty() && formParams.stream().noneMatch(FormAwareSwaggerConverter::isFileParameter);
    }

    private static Parameter resolveV2Parameter(Parameter param, Map<String, Parameter> globalParams) {
        return param instanceof RefParameter ref ? globalParams.get(ref.getSimpleRef()) : param;
    }

    private static boolean isFileParameter(Parameter param) {
        return param instanceof SerializableParameter serializable && "file".equalsIgnoreCase(serializable.getType());
    }
}
