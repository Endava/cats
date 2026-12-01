package com.endava.cats.report.error.contract;

import com.endava.cats.report.error.fields.ErrorFieldRole;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.ArraySchema;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class ErrorSchemaFieldsTest {

    @Test
    void shouldReturnNoneForNullOrEmptySchemas() {
        ErrorSchemaFields reader = new ErrorSchemaFields(Map.of());

        Assertions.assertThat(reader.contractOf(null)).isEqualTo(ErrorResponseContract.NONE);
        Assertions.assertThat(reader.contractOf(new ObjectSchema())).isEqualTo(ErrorResponseContract.NONE);
    }

    @Test
    void shouldPromotePlainDescriptiveStringsToMessageWhenNoMessageRoleIsDeclared() {
        ObjectSchema schema = new ObjectSchema();
        schema.addProperty("title", new StringSchema());
        schema.addProperty("error", new StringSchema());
        schema.addProperty("statusCode", new StringSchema());
        schema.addProperty("explanation", new StringSchema());
        schema.addProperty("request_id", new StringSchema());
        schema.addProperty("occurredAt", new StringSchema().format("date-time"));
        schema.addProperty("retryCount", new IntegerSchema());
        schema.setRequired(List.of("explanation"));

        ErrorResponseContract contract = new ErrorSchemaFields(Map.of()).contractOf(schema);

        Assertions.assertThat(contract.topLevelFields()).contains("explanation", "request_id", "occurredAt");
        Assertions.assertThat(contract.requiredFields()).containsExactly("explanation");
        Assertions.assertThat(contract.roles())
                .containsEntry("explanation", ErrorFieldRole.MESSAGE)
                .containsEntry("request_id", ErrorFieldRole.VARIABLE)
                .containsEntry("occurredAt", ErrorFieldRole.VARIABLE)
                .doesNotContainKey("title")
                .doesNotContainKey("retryCount");
    }

    @Test
    void shouldResolveRefsCompositionsArraysAndStopAtMaxDepth() {
        ObjectSchema itemSchema = new ObjectSchema();
        itemSchema.addProperty("message", new StringSchema());
        itemSchema.addProperty("correlationUuid", new StringSchema().format("uuid"));

        ObjectSchema baseSchema = new ObjectSchema();
        baseSchema.addProperty("traceId", new StringSchema());
        baseSchema.setRequired(List.of("traceId"));

        ObjectSchema deepLevel = new ObjectSchema();
        deepLevel.addProperty("leafField", new StringSchema());
        for (int i = 0; i < 6; i++) {
            ObjectSchema wrapper = new ObjectSchema();
            wrapper.addProperty("lvl" + i, deepLevel);
            deepLevel = wrapper;
        }

        Schema<?> composed = new Schema<>();
        composed.setAllOf(List.of(new Schema<>().$ref("#/components/schemas/BaseError")));
        ObjectSchema extra = new ObjectSchema();
        extra.addProperty("items", new ArraySchema().items(new Schema<>().$ref("#/components/schemas/ErrorItem")));
        extra.addProperty("deep", deepLevel);
        extra.addProperty("extraHint", new StringSchema());
        composed.setOneOf(List.of(extra));

        ErrorSchemaFields reader = new ErrorSchemaFields(Map.of(
                "BaseError", baseSchema,
                "ErrorItem", itemSchema));

        ErrorResponseContract contract = reader.contractOf(composed);

        Assertions.assertThat(contract.requiredFields()).contains("traceId");
        Assertions.assertThat(contract.roles())
                .containsEntry("traceId", ErrorFieldRole.VARIABLE)
                .containsEntry("message", ErrorFieldRole.MESSAGE)
                .containsEntry("correlationUuid", ErrorFieldRole.VARIABLE)
                .doesNotContainKey("extraHint")
                .doesNotContainKey("leafField");
    }
}
