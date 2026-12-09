package com.endava.cats.openapi.handler.collector;

import com.endava.cats.openapi.handler.api.SchemaLocation;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.IntegerSchema;
import io.swagger.v3.oas.models.media.NumberSchema;
import io.swagger.v3.oas.models.media.StringSchema;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class NumericSchemaCollectorTest {
    @Test
    void shouldRetainIntegersAndDecimalsButExcludeNumericLookingStrings() {
        var collector = new NumericSchemaCollector();
        var quantityLocation = new SchemaLocation("/orders", "POST", "quantity", "/quantity");
        var priceLocation = new SchemaLocation("/orders", "POST", "price", "/price");
        var referenceLocation = new SchemaLocation("/orders", "POST", "reference", "/reference");
        var quantity = new IntegerSchema();
        var price = new NumberSchema();
        var reference = new StringSchema().example("123");

        collector.handle(quantityLocation, quantity);
        collector.handle(referenceLocation, reference);
        collector.handle(priceLocation, price);

        assertThat(collector.getNumericSchemas())
                .containsOnlyKeys(quantityLocation, priceLocation)
                .containsEntry(quantityLocation, quantity)
                .containsEntry(priceLocation, price);
    }
}
