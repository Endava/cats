package com.endava.cats.command.triage;

import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.Paths;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import io.swagger.v3.oas.models.parameters.RequestBody;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

@QuarkusTest
class RequestSchemaLookupTest {

    @Test
    void shouldReturnEmptyWhenNoContractOrUnknownOperation() {
        RequestSchemaLookup none = RequestSchemaLookup.none();
        Assertions.assertThat(none.requestSchema("/pets", "POST")).isEmpty();
        Assertions.assertThat(none.property("/pets", "POST", "name")).isEmpty();
        Assertions.assertThat(none.findPropertyPath("/pets", "POST", "name")).isEmpty();

        OpenAPI noPaths = new OpenAPI();
        RequestSchemaLookup lookup = new RequestSchemaLookup(noPaths);
        Assertions.assertThat(lookup.requestSchema(null, "GET")).isEmpty();
        Assertions.assertThat(lookup.requestSchema("/missing", "GET")).isEmpty();
        Assertions.assertThat(lookup.resolve(null)).isNotNull();
    }

    @Test
    void shouldResolveComposedBodyParametersArrayWildcardsCyclesAndDepthLimit() {
        Schema<Object> baseSchema = new Schema<>().type("object")
                .addProperty("orderId", new Schema<>().type("string"));
        Schema<Object> itemSchema = new Schema<>().type("object")
                .addProperty("skuCode", new Schema<>().type("string"));
        Schema<Object> itemsArray = new Schema<>().type("array").items(itemSchema);

        Schema<Object> deep5 = new Schema<>().type("object").addProperty("tooDeep", new Schema<>().type("string"));
        Schema<Object> deep4 = new Schema<>().type("object").addProperty("d4", deep5);
        Schema<Object> deep3 = new Schema<>().type("object").addProperty("d3", deep4);
        Schema<Object> deep2 = new Schema<>().type("object").addProperty("d2", deep3);
        Schema<Object> deep1 = new Schema<>().type("object").addProperty("d1", deep2);
        Schema<Object> cyclic = new Schema<>().type("object");
        cyclic.addProperty("self", cyclic);

        Schema<Object> orderBody = new Schema<>().type("object")
                .allOf(List.of(new Schema<>().$ref("#/components/schemas/BaseOrder")))
                .addProperty("items", itemsArray)
                .addProperty("nested", deep1)
                .addProperty("loop", cyclic);

        Operation postOrder = new Operation().requestBody(new RequestBody().content(new Content()
                .addMediaType("application/xml", new MediaType().schema(orderBody))));

        Operation getOrder = new Operation().parameters(List.of(
                new Parameter().name("filter_id").in("query").schema(new Schema<>().type("integer")),
                new Parameter().name(null).in("query").schema(new Schema<>().type("string")),
                new Parameter().name("noSchema").in("query")));

        Operation emptyGet = new Operation();

        OpenAPI api = new OpenAPI()
                .components(new Components().schemas(Map.of("BaseOrder", baseSchema)))
                .paths(new Paths()
                        .addPathItem("/orders", new PathItem().post(postOrder).get(getOrder))
                        .addPathItem("/empty", new PathItem().get(emptyGet)));

        RequestSchemaLookup lookup = new RequestSchemaLookup(api);

        Assertions.assertThat(lookup.property("/orders", "POST", "orderId"))
                .isPresent().get().extracting(Schema::getType).isEqualTo("string");
        Assertions.assertThat(lookup.property("/orders", "POST", "items[*].skuCode"))
                .isPresent().get().extracting(Schema::getType).isEqualTo("string");
        Assertions.assertThat(lookup.property("/orders", "POST", "missing")).isEmpty();
        Assertions.assertThat(lookup.findPropertyPath("/orders", "POST", "skucode"))
                .contains("items[*].skuCode");
        Assertions.assertThat(lookup.findPropertyPath("/orders", "POST", "toodeep")).isEmpty();
        Assertions.assertThat(lookup.findPropertyPath("/orders", "POST", "absent")).isEmpty();

        Assertions.assertThat(lookup.property("/orders", "GET", "filter_id"))
                .isPresent().get().extracting(Schema::getType).isEqualTo("integer");
        Assertions.assertThat(lookup.requestSchema("/empty", "GET")).isEmpty();
        Assertions.assertThat(lookup.requestSchema("/orders", "INVALID")).isEmpty();
    }
}
