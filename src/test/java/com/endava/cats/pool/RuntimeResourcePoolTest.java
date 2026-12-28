package com.endava.cats.pool;

import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.io.ServiceData;
import com.endava.cats.model.CatsHeader;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.CatsResponse;
import com.endava.cats.model.CatsResultFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.model.ResourceCorrelation;
import com.endava.cats.util.JsonUtils;
import com.endava.cats.util.KeyValuePair;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@QuarkusTest
class RuntimeResourcePoolTest {
    private ProcessingArguments processingArguments;
    private FilesArguments filesArguments;
    private RuntimeResourcePool resourcePool;

    @BeforeEach
    void setup() throws Exception {
        processingArguments = new ProcessingArguments();
        filesArguments = new FilesArguments();
        filesArguments.loadRefData();
        filesArguments.loadQueryParams();
        filesArguments.loadURLParams();
        filesArguments.loadHeaders();
        resourcePool = new RuntimeResourcePool(processingArguments, filesArguments);
    }

    @Test
    void shouldDoNothingWhenRuntimeResourceReuseIsDisabled() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", false);
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).isEqualTo("{\"customerId\":\"generated\"}");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"201,200,true", "200,403,false", "302,200,false", "401,200,false", "403,200,false", "404,200,false", "500,200,false"})
    void shouldRequireBothTransportAndEffectiveSuccessForResourceReuse(int wireStatus, int effectiveStatus, boolean reusable) {
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(effectiveStatus, "{\"id\":\"customer-42\"}").toBuilder().wireResponseCode(wireStatus).build());

        String input = "{\"customerId\":\"generated\"}";
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}", input), input);

        Assertions.assertThat(result.payload()).isEqualTo(reusable ? "{\"customerId\":\"customer-42\"}" : input);
        Assertions.assertThat(result.correlations()).hasSize(reusable ? 1 : 0);
    }

    @Test
    void shouldStillEnrichPathParamsPayloadWhenReplaceRefDataIsFalseAndReplaceUrlParamsIsTrue() {
        enableResourceReuse();
        resourcePool.observe(postData("/billing-plans", "{}"), request("POST", "/billing-plans", "{}"),
                response(201, "{\"planId\":\"plan_01m5hkgez95et4getn6kaprt2n\"}"));

        ServiceData patchEmptyBody = ServiceData.builder()
                .relativePath("/billing-plans/{planId}")
                .httpMethod(HttpMethod.PATCH)
                .contentType("application/json")
                .payload("{}")
                .pathParamsPayload("{\"planId\":\"LLHQCSWGOHGVTDUQWHKGOHNNUTAHUMMKDZEUR\"}")
                .replaceRefData(false)
                .replaceUrlParams(true)
                .mutationTarget(RequestTarget.requestBody())
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(patchEmptyBody, "{}");

        Assertions.assertThat(result.payload()).isEqualTo("{}");
        Assertions.assertThat(result.pathParamsPayload()).contains("plan_01m5hkgez95et4getn6kaprt2n");
    }

    @Test
    void shouldPreserveUnquotedNumericAndBooleanTypesOnFuzzedIdentifierFields() {
        enableResourceReuse();
        resourcePool.observe(postData("/billing-invoices", "{}"), request("POST", "/billing-invoices", "{}"),
                response(200, "{\"invoiceId\":\"inv_1\",\"paymentId\":\"pay-2024-001234\"}"));

        String originalPayload = "{\"partyId\":\"party_1\",\"paymentId\":\"pay-2024-001234\"}";
        String fuzzedNumericPayload = "{\"partyId\":\"party_1\",\"paymentId\":2}";
        ServiceData data = ServiceData.builder()
                .relativePath("/billing-invoices")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .originalPayload(originalPayload)
                .payload(fuzzedNumericPayload)
                .mutationTarget(RequestTarget.body("paymentId"))
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(data, fuzzedNumericPayload);

        Assertions.assertThat(result.payload()).contains("\"paymentId\":2").doesNotContain("\"paymentId\":\"2\"");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldReusePostResponseIdForLaterPathParameter() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-42");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation -> {
            Assertions.assertThat(correlation.getSourceMethod()).isEqualTo("POST");
            Assertions.assertThat(correlation.getSourcePath()).isEqualTo("/customers");
            Assertions.assertThat(correlation.getSourceLocation()).isEqualTo("response.body.$.id");
            Assertions.assertThat(correlation.getTargetLocation()).isEqualTo("path");
            Assertions.assertThat(correlation.getTargetField()).isEqualTo("customerId");
            Assertions.assertThat(correlation.getValue()).isEqualTo("customer-42");
        });
    }

    @Test
    void shouldReuseNonIdResponseFieldsWhenTheyIdentifyPathResources() {
        enableResourceReuse();
        ServiceData createEntry = postData("/collections/{collectionKey}/entries", "{}");
        resourcePool.observe(createEntry,
                request("POST", "/collections/collection-42/entries", "{}"),
                response(201, "{\"locator\":\"issued-locator\"}"));

        ServiceData getEntry = getData("/collections/{collectionKey}/entries/{locator}",
                "{\"collectionKey\":\"generated-collection\",\"locator\":\"generated-locator\"}");
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getEntry, getEntry.getPayload());

        Assertions.assertThat(result.payload()).contains("collection-42", "issued-locator")
                .doesNotContain("generated-collection", "generated-locator");
        Assertions.assertThat(result.correlations())
                .extracting(ResourceCorrelation::getTargetField)
                .containsExactlyInAnyOrder("collectionKey", "locator");
        Assertions.assertThat(result.correlations())
                .filteredOn(correlation -> correlation.getTargetField().equals("locator"))
                .singleElement()
                .satisfies(correlation -> Assertions.assertThat(correlation.getSourceLocation())
                        .isEqualTo("response.body.$.locator"));
    }

    @Test
    void shouldCaptureNonIdFieldsFromBulkCreationResponses() {
        enableResourceReuse();
        ServiceData createBulk = postData("/collections/{collectionKey}/entries/bulk", "[]");
        resourcePool.observe(createBulk,
                request("POST", "/collections/collection-42/entries/bulk", "[]"),
                response(201, "[{\"locator\":\"first-locator\"},{\"locator\":\"second-locator\"}]"));

        ServiceData getEntry = getData("/collections/{collectionKey}/entries/{locator}",
                "{\"collectionKey\":\"generated-collection\",\"locator\":\"generated-locator\"}");
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getEntry, getEntry.getPayload());

        Assertions.assertThat(result.payload()).contains("collection-42", "second-locator")
                .doesNotContain("generated-collection", "generated-locator");
        Assertions.assertThat(result.correlations())
                .extracting(ResourceCorrelation::getTargetField)
                .containsExactlyInAnyOrder("collectionKey", "locator");
    }

    @Test
    void shouldBindParentAndChildPathParametersFromSameResourceInstanceEvenWhenNewerParentExists() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        resourcePool.observe(postData("/customers/{customerId}/orders", "{}"),
                request("POST", "/customers/customer-1/orders", "{}"),
                response(201, "{\"id\":\"order-1\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-2-without-orders\"}"));

        ServiceData getOrder = getData("/customers/{customerId}/orders/{orderId}",
                "{\"customerId\":\"generated-customer\",\"orderId\":\"generated-order\"}");
        RuntimeResourcePool.ResolvedRequest getResult = resourcePool.enrich(getOrder, getOrder.getPayload());

        Assertions.assertThat(getResult.payload())
                .contains("\"customerId\":\"customer-1\"", "\"orderId\":\"order-1\"")
                .doesNotContain("customer-2-without-orders");

        ServiceData deleteOrder = ServiceData.builder()
                .relativePath("/customers/{customerId}/orders/{orderId}")
                .contractPath("/customers/{customerId}/orders/{orderId}")
                .payload("{\"customerId\":\"generated-customer\",\"orderId\":\"generated-order\"}")
                .httpMethod(HttpMethod.DELETE)
                .contentType("application/json")
                .build();
        Map<String, String> deleteParams = resourcePool.resolvePathParameters(deleteOrder);

        Assertions.assertThat(deleteParams)
                .containsEntry("customerId", "customer-1")
                .containsEntry("orderId", "order-1");
    }

    @Test
    void shouldAssociateGenericIdsWithResourcesBeforeAnActionPathSegment() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers/batch", "[]"), request("POST", "/customers/batch", "[]"),
                response(201, "[{\"id\":\"customer-from-batch\"}]"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-from-batch").doesNotContain("generated");
    }

    @Test
    void shouldNotAliasChildResponseIdAsParentIdentifierOnNestedCollectionPath() {
        enableResourceReuse();
        ServiceData createOrder = postData("/customers/{customerId}/orders", "{}");
        resourcePool.observe(createOrder,
                request("POST", "/customers/100/orders", "{}"),
                response(201, "{\"id\":\"order-uuid-999\"}"));

        ServiceData invoicePost = postData("/invoices",
                "{\"customerId\":\"00000000-0000-0000-0000-000000000000\",\"orderId\":\"generated-order\"}");
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(invoicePost, invoicePost.getPayload());

        Assertions.assertThat(result.payload())
                .contains("\"orderId\":\"order-uuid-999\"")
                .doesNotContain("\"customerId\":\"order-uuid-999\"");
    }

    @Test
    void shouldRecordFieldsOfQueryObjectsAsQueryParametersAndReuseOnlyIdentifiers() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"), response(201, "{\"id\":\"ord_42\",\"note\":\"created\"}"));
        ServiceData search = ServiceData.builder().relativePath("/search").contractPath("/search").httpMethod(HttpMethod.GET)
                .payload("{\"filter\":{\"orderId\":\"generated\",\"note\":\"kept\"}}").queryParams(Set.of("filter")).headers(Set.of()).build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(search, search.getPayload());

        Assertions.assertThat(result.payload()).isEqualTo("{\"filter\":{\"orderId\":\"ord_42\",\"note\":\"kept\"}}");
        Assertions.assertThat(result.correlations()).extracting(ResourceCorrelation::getTarget).containsExactly(RequestTarget.query("filter#orderId"));
    }

    @ParameterizedTest
    @CsvSource({"true,CLOSED", "false,NEW"})
    void shouldKeepQueryValuesSetByFlowSteps(boolean setByStep, String expected) {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"), response(201, "{\"id\":\"ord_1\",\"status\":\"NEW\"}"));
        ServiceData update = ServiceData.builder().relativePath("/orders/{id}").contractPath("/orders/{id}").httpMethod(HttpMethod.PUT).payload("{}")
                .pathParamsPayload("{\"id\":\"ord_1\",\"status\":\"CLOSED\"}").queryParams(Set.of("status")).headers(Set.of()).replaceRefData(false)
                .stepUrlParams(setByStep ? Set.of("status") : Set.of()).build();

        Assertions.assertThat(resourcePool.enrich(update, "{}").pathParamsPayload()).contains("\"status\":\"%s\"".formatted(expected));
    }

    @Test
    void shouldEnrichPrimitiveIdentifierArraysInTopLevelAndNestedRequestBodies() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));

        ServiceData groupPost = postData("/groups",
                "{\"customerIds\":[\"generated-1\",\"generated-2\"],\"filter\":{\"customer_ids\":[\"generated-3\"]}}");
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(groupPost, groupPost.getPayload());

        Assertions.assertThat(result.payload())
                .contains("\"customerIds\":[\"customer-42\",\"customer-42\"]")
                .contains("\"customer_ids\":[\"customer-42\"]")
                .doesNotContain("generated-1", "generated-2", "generated-3");
        Assertions.assertThat(result.correlations())
                .extracting(ResourceCorrelation::getTargetField)
                .containsExactlyInAnyOrder("customerIds", "filter#customer_ids");
    }

    @Test
    void shouldReturnAlternativePathParameterValueExcludingCurrentValue() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-2\"}"));

        Assertions.assertThat(resourcePool.alternativePathParameterValue(
                        "/customers/{customerId}/orders/{orderId}", "customerId", "customer-2"))
                .contains("customer-1");
        Assertions.assertThat(resourcePool.alternativePathParameterValue(
                        "/customers/{customerId}/orders/{orderId}", "customerId", "customer-1"))
                .contains("customer-2");
    }

    @Test
    void shouldResolveGenericPathIdFromQualifiedResponseFieldAndPreferItOverUnrelatedGenericId() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"id\":\"order-1\",\"customerId\":\"customer-42\"}"));

        ServiceData customerGet = getData("/customers/{id}", "{\"id\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(customerGet, customerGet.getPayload());

        Assertions.assertThat(result.payload()).contains("customer-42").doesNotContain("order-1", "generated");
    }

    @Test
    void shouldCaptureNestedArrayChildIdsAndKeepNestedObjectIdsScopedToTheirOwnEntity() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"id\":\"order-1\",\"customer\":{\"id\":\"customer-42\"},\"lineItems\":[{\"id\":\"item-10\"}]}"));

        ServiceData lineItemGet = getData("/orders/{orderId}/lineItems/{lineItemId}",
                "{\"orderId\":\"generated-order\",\"lineItemId\":\"generated-item\"}");
        RuntimeResourcePool.ResolvedRequest lineItemResult = resourcePool.enrich(lineItemGet, lineItemGet.getPayload());

        Assertions.assertThat(lineItemResult.payload())
                .contains("\"orderId\":\"order-1\"")
                .contains("\"lineItemId\":\"item-10\"")
                .doesNotContain("customer-42", "generated-order", "generated-item");

        ServiceData customerGet = getData("/customers/{customerId}", "{\"customerId\":\"generated-customer\"}");
        RuntimeResourcePool.ResolvedRequest customerResult = resourcePool.enrich(customerGet, customerGet.getPayload());
        Assertions.assertThat(customerResult.payload()).contains("customer-42").doesNotContain("order-1", "item-10");
    }

    @Test
    void shouldAssociateNestedGenericIdsWithIrregularResourceNames() {
        enableResourceReuse();
        resourcePool.observe(postData("/people", "{}"), request("POST", "/people", "{}"),
                response(201, "{\"data\":{\"id\":\"person-42\"}}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/people/{personId}",
                "{\"personId\":\"generated\"}"), "{\"personId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("person-42").doesNotContain("generated");
    }

    @Test
    void shouldCaptureResourcesFromWrappedBulkCreationResponses() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers/batch", "[]"), request("POST", "/customers/batch", "[]"),
                response(201, "{\"items\":[{\"id\":\"first-customer\"},{\"id\":\"second-customer\"}]}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("second-customer").doesNotContain("generated");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation ->
                Assertions.assertThat(correlation.getSourceLocation()).isEqualTo("response.body.$.items[].id"));
    }

    @Test
    void shouldReuseCollectionGetResponseIds() {
        enableResourceReuse();
        ServiceData collectionGet = getData("/customers", "{}");
        resourcePool.observe(collectionGet, request("GET", "/customers", "{}"),
                response(200, "[{\"id\":\"customer-from-get\"}]"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-from-get");
        Assertions.assertThat(result.correlations()).singleElement()
                .satisfies(correlation -> Assertions.assertThat(correlation.getSourceMethod()).isEqualTo("GET"));
    }

    @Test
    void shouldReuseIdsFromWrappedCollectionGetResponses() {
        enableResourceReuse();
        ServiceData collectionGet = getData("/customers", "{}");
        resourcePool.observe(collectionGet, request("GET", "/customers", "{}"),
                response(200, "{\"items\":[{\"id\":\"wrapped-customer\"}],\"total\":1}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("wrapped-customer");
    }

    @Test
    void shouldReuseIdsFromDeeplyWrappedCollectionGetResponses() {
        enableResourceReuse();
        ServiceData collectionGet = getData("/customers", "{}");
        resourcePool.observe(collectionGet, request("GET", "/customers", "{}"),
                response(200, "{\"data\":{\"items\":[{\"id\":\"deeply-wrapped-customer\"}]}}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("deeply-wrapped-customer");
    }

    @Test
    void shouldReuseCleanSingleResourceGetPathButIgnoreItsResponseBody() {
        enableResourceReuse();
        ServiceData itemGet = getData("/customers/{customerId}", "{\"customerId\":\"existing\"}");
        resourcePool.observe(itemGet, request("GET", "/customers/existing", itemGet.getPayload()),
                response(200, "{\"id\":\"different-response-id\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}/orders",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("existing")
                .doesNotContain("generated", "different-response-id");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation ->
                Assertions.assertThat(correlation.getSourceLocation()).isEqualTo("request.path.customerId"));
    }

    @Test
    void shouldExtractSuccessfulItemPathValuesWithTrailingSlash() {
        enableResourceReuse();
        ServiceData itemGet = getData("/customers/{customerId}/", "{\"customerId\":\"existing\"}");
        resourcePool.observe(itemGet, request("GET", "/customers/existing/", itemGet.getPayload()),
                response(200, "{}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}/orders",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("existing").doesNotContain("generated");
    }

    @Test
    void shouldReusePutResponseIds() {
        enableResourceReuse();
        ServiceData put = ServiceData.builder().relativePath("/customers").payload("{}")
                .httpMethod(HttpMethod.PUT).contentType("application/json").build();
        resourcePool.observe(put, request("PUT", "/customers", "{}"),
                response(200, "{\"id\":\"customer-from-put\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-from-put");
    }

    @Test
    void shouldReusePatchResponseResources() {
        enableResourceReuse();
        ServiceData patch = ServiceData.builder().relativePath("/customers/{customerId}")
                .payload("{\"name\":\"updated\"}").httpMethod(HttpMethod.PATCH)
                .contentType("application/merge-patch+json").build();
        resourcePool.observe(patch, request("PATCH", "/customers/customer-42", patch.getPayload()),
                response(200, "{\"id\":\"customer-42\",\"name\":\"updated\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(
                getData("/customers/{customerId}", "{\"customerId\":\"generated\"}"),
                "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-42").doesNotContain("generated");
    }

    @Test
    void shouldReusePrimitiveValuesFromSuccessfulRequestBodies() {
        enableResourceReuse();
        ServiceData create = postData("/customers", "{\"externalId\":\"external-42\",\"name\":\"customer\"}");
        resourcePool.observe(create, request("POST", "/customers", create.getPayload()),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData target = postData("/orders", "{\"externalId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("external-42").doesNotContain("generated");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation ->
                Assertions.assertThat(correlation.getSourceLocation()).isEqualTo("request.body.$.externalId"));
    }

    @Test
    void shouldPreferResponseValueOverSuccessfulRequestValue() {
        enableResourceReuse();
        ServiceData create = postData("/customers", "{\"id\":\"client-id\"}");
        resourcePool.observe(create, request("POST", "/customers", create.getPayload()),
                response(201, "{\"id\":\"server-id\"}"));
        ServiceData target = getData("/customers/{id}", "{\"id\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("server-id").doesNotContain("client-id");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation ->
                Assertions.assertThat(correlation.getSourceLocation()).isEqualTo("response.body.$.id"));
    }

    @Test
    void shouldCaptureSuccessfulRequestBodyWhenResponseIsEmpty() {
        enableResourceReuse();
        ServiceData update = ServiceData.builder().relativePath("/customers").payload("{\"externalId\":\"external-42\"}")
                .httpMethod(HttpMethod.PUT).contentType("application/json").build();
        resourcePool.observe(update, request("PUT", "/customers", update.getPayload()), response(204, ""));
        ServiceData target = postData("/orders", "{\"externalId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("external-42").doesNotContain("generated");
    }

    @Test
    void shouldAlignBulkRequestAndResponseObjectsByIndex() {
        enableResourceReuse();
        ServiceData bulk = postData("/customers/batch",
                "[{\"externalId\":\"external-1\"},{\"externalId\":\"external-2\"}]");
        resourcePool.observe(bulk, request("POST", "/customers/batch", bulk.getPayload()),
                response(201, "[{\"id\":\"customer-1\"},{\"id\":\"customer-2\"}]"));
        ServiceData target = postData("/orders", "{\"externalId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("external-2").doesNotContain("generated");
    }

    @Test
    void shouldNotGuessBulkPairingWhenRequestAndResponseCountsDiffer() {
        enableResourceReuse();
        ServiceData bulk = postData("/customers/batch", "[{\"externalId\":\"external-1\"}]");
        resourcePool.observe(bulk, request("POST", "/customers/batch", bulk.getPayload()),
                response(201, "[{\"id\":\"customer-1\"},{\"id\":\"customer-2\"}]"));
        ServiceData target = postData("/orders", "{\"externalId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("generated").doesNotContain("external-1");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldNotPairBulkObjectsAcrossNonObjectRequestElements() {
        enableResourceReuse();
        ServiceData bulk = postData("/customers/batch",
                "[{\"externalId\":\"external-1\"},null,{\"externalId\":\"external-3\"}]");
        resourcePool.observe(bulk, request("POST", "/customers/batch", bulk.getPayload()),
                response(201, "[{\"id\":\"customer-1\"},{\"id\":\"customer-2\"}]"));
        ServiceData target = postData("/orders", "{\"externalId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("generated")
                .doesNotContain("external-1", "external-3");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldNotPairBulkObjectsAcrossNonObjectResponseElements() {
        enableResourceReuse();
        ServiceData bulk = postData("/customers/batch",
                "[{\"externalId\":\"external-1\"},{\"externalId\":\"external-2\"}]");
        resourcePool.observe(bulk, request("POST", "/customers/batch", bulk.getPayload()),
                response(201, "[{\"id\":\"customer-1\"},null,{\"id\":\"customer-3\"}]"));
        ServiceData target = postData("/orders", "{\"externalId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("generated")
                .doesNotContain("external-1", "external-2");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldNotCaptureMutatedRequestBodyValues() {
        enableResourceReuse();
        ServiceData fuzzedCreate = ServiceData.builder().relativePath("/customers")
                .payload("{\"externalId\":\"mutated-external\"}").mutationTarget(RequestTarget.body("externalId"))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(fuzzedCreate, request("POST", "/customers", fuzzedCreate.getPayload()),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData target = postData("/orders", "{\"externalId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("generated").doesNotContain("mutated-external");
    }

    @Test
    void shouldReuseValidBodyDataWhenOnlyAHeaderWasFuzzed() {
        enableResourceReuse();
        String original = "{\"externalId\":\"generated\"}";
        ServiceData headerFuzzed = ServiceData.builder().relativePath("/customers").contractPath("/customers")
                .payload(original).originalPayload(original).mutationTarget(RequestTarget.header("X-Trace"))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(headerFuzzed, request("POST", "/customers", "{\"externalId\":\"accepted\"}"),
                response(201, "{\"id\":\"customer-42\"}"));

        String baseline = resourcePool.applySuccessfulRequestBaseline(bodyData("/customers", HttpMethod.POST,
                original, original));
        RuntimeResourcePool.ResolvedRequest correlated = resourcePool.enrich(
                postData("/orders", "{\"externalId\":\"generated\"}"), "{\"externalId\":\"generated\"}");

        Assertions.assertThat(baseline).contains("accepted").doesNotContain("generated");
        Assertions.assertThat(correlated.payload()).contains("accepted").doesNotContain("generated");
    }

    @Test
    void shouldReuseSuccessfulRequestAsBaselineWhilePreservingReplacementMutation() {
        enableResourceReuse();
        String original = "{\"country\":\"generated\",\"currency\":\"USD\",\"name\":\"generated\"}";
        ServiceData clean = bodyData("/customers", HttpMethod.POST, original, original);
        resourcePool.observe(clean, request("POST", "/customers",
                        "{\"country\":\"DE\",\"currency\":\"EUR\",\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzed = bodyData("/customers", HttpMethod.POST, original,
                "{\"country\":\"generated\",\"currency\":\"USD\",\"name\":\"invalid\"}");

        String result = resourcePool.applySuccessfulRequestBaseline(fuzzed);

        Assertions.assertThat(result).contains("\"country\":\"DE\"", "\"currency\":\"EUR\"", "\"name\":\"invalid\"")
                .doesNotContain("\"name\":\"accepted\"");
    }

    @Test
    void shouldApplyPrefixMutationToSuccessfulBaselineValue() {
        enableResourceReuse();
        String original = "{\"customerId\":\"generated\",\"name\":\"generated\"}";
        ServiceData clean = bodyData("/orders", HttpMethod.POST, original, original);
        resourcePool.observe(clean, request("POST", "/orders",
                        "{\"customerId\":\"customer-42\",\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"order-42\"}"));
        ServiceData fuzzed = bodyData("/orders", HttpMethod.POST, original,
                "{\"customerId\":\"  generated\",\"name\":\"generated\"}");

        String result = resourcePool.applySuccessfulRequestBaseline(fuzzed);

        Assertions.assertThat(result).contains("\"customerId\":\"  customer-42\"", "\"name\":\"accepted\"");
    }

    @Test
    void shouldReplaceAStaleBaselineIdentifierWithAnActiveRuntimeResource() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-old\"}"));
        String original = "{\"customerId\":\"generated\",\"name\":\"generated\"}";
        ServiceData cleanOrder = bodyData("/orders", HttpMethod.POST, original, original);
        resourcePool.observe(cleanOrder, request("POST", "/orders",
                        "{\"customerId\":\"customer-old\",\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"order-42\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/customers/{customerId}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        resourcePool.observe(delete, request("DELETE", "/customers/customer-old", "{}"), response(204, ""));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-new\"}"));
        ServiceData fuzzedOrder = ServiceData.builder().relativePath("/orders").contractPath("/orders")
                .payload("{\"customerId\":\"generated\",\"name\":\"invalid\"}").originalPayload(original)
                .mutationTarget(RequestTarget.body("name")).httpMethod(HttpMethod.POST)
                .contentType("application/json").build();

        String baseline = resourcePool.applySuccessfulRequestBaseline(fuzzedOrder);
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(fuzzedOrder, baseline);

        Assertions.assertThat(baseline).contains("generated", "invalid").doesNotContain("customer-old");
        Assertions.assertThat(result.payload()).contains("customer-new", "invalid").doesNotContain("customer-old");
    }

    @Test
    void shouldPreserveAddedAndRemovedFieldsWhenApplyingSuccessfulBaseline() {
        enableResourceReuse();
        String original = "{\"kept\":\"generated\",\"removed\":\"generated\"}";
        ServiceData clean = bodyData("/orders", HttpMethod.PUT, original, original);
        resourcePool.observe(clean, request("PUT", "/orders",
                        "{\"kept\":\"accepted\",\"removed\":\"accepted\",\"serverDefault\":\"present\"}"),
                response(200, "{\"id\":\"order-42\"}"));
        ServiceData fuzzed = bodyData("/orders", HttpMethod.PUT, original,
                "{\"kept\":\"generated\",\"added\":\"fuzzed\"}");

        String result = resourcePool.applySuccessfulRequestBaseline(fuzzed);

        Assertions.assertThat(result).contains("\"kept\":\"accepted\"", "\"added\":\"fuzzed\"",
                        "\"serverDefault\":\"present\"")
                .doesNotContain("removed");
    }

    @Test
    void shouldPreserveBaselineElementsWhenArrayLengthChangesOrElementsAreDuplicated() {
        enableResourceReuse();
        String original = "{\"items\":[{\"customerId\":\"gen-1\",\"qty\":1},{\"customerId\":\"gen-2\",\"qty\":2}]}";
        ServiceData clean = bodyData("/orders", HttpMethod.POST, original, original);
        resourcePool.observe(clean, request("POST", "/orders",
                        "{\"items\":[{\"customerId\":\"cust-1\",\"qty\":1},{\"customerId\":\"cust-2\",\"qty\":2}]}"),
                response(201, "{\"id\":\"order-42\"}"));

        ServiceData duplicatedAndExtended = bodyData("/orders", HttpMethod.POST, original,
                "{\"items\":[{\"customerId\":\"gen-1\",\"qty\":1},{\"customerId\":\"gen-1\",\"qty\":1},{\"customerId\":\"extra\",\"qty\":9}]}");

        String result = resourcePool.applySuccessfulRequestBaseline(duplicatedAndExtended);

        Assertions.assertThat(result).isEqualTo(
                "{\"items\":[{\"customerId\":\"cust-1\",\"qty\":1},{\"customerId\":\"cust-1\",\"qty\":1},{\"customerId\":\"extra\",\"qty\":9}]}");
    }

    @Test
    void shouldScopeSuccessfulBaselinesByOperationMethodContentTypeAndVariant() {
        enableResourceReuse();
        String original = "{\"variantA\":\"generated\"}";
        ServiceData clean = bodyData("/orders", HttpMethod.POST, original, original);
        resourcePool.observe(clean, request("POST", "/orders", "{\"variantA\":\"accepted\"}"),
                response(201, "{\"id\":\"order-42\"}"));

        ServiceData otherPath = bodyData("/invoices", HttpMethod.POST, original, original);
        ServiceData otherMethod = bodyData("/orders", HttpMethod.PUT, original, original);
        ServiceData otherVariant = bodyData("/orders", HttpMethod.POST,
                "{\"variantB\":\"generated\"}", "{\"variantB\":\"generated\"}");
        ServiceData otherContentType = ServiceData.builder().relativePath("/orders").contractPath("/orders")
                .payload(original).originalPayload(original).httpMethod(HttpMethod.POST)
                .contentType("application/problem+json").build();

        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(otherPath)).isEqualTo(original);
        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(otherMethod)).isEqualTo(original);
        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(otherVariant)).contains("variantB", "generated");
        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(otherContentType)).isEqualTo(original);
    }

    @Test
    void shouldShareSuccessfulBaselineAcrossJsonContentTypeParameters() {
        enableResourceReuse();
        String original = "{\"name\":\"generated\"}";
        ServiceData clean = ServiceData.builder().relativePath("/customers").contractPath("/customers")
                .payload(original).originalPayload(original).httpMethod(HttpMethod.POST)
                .contentType("application/json; charset=UTF-8").build();
        resourcePool.observe(clean, request("POST", "/customers", "{\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"customer-42\"}"));

        String result = resourcePool.applySuccessfulRequestBaseline(
                bodyData("/customers", HttpMethod.POST, original, original));

        Assertions.assertThat(result).contains("accepted").doesNotContain("generated");
    }

    @Test
    void shouldStoreAndApplySuccessfulBaselineForFormUrlEncodedRequests() {
        enableResourceReuse();
        String original = "{\"customerId\":\"generated\",\"name\":\"generated\"}";
        ServiceData cleanForm = ServiceData.builder().relativePath("/orders").contractPath("/orders")
                .payload(original).originalPayload(original).httpMethod(HttpMethod.POST)
                .contentType("application/x-www-form-urlencoded").build();
        RuntimeResourcePool.ResolvedRequest resolved = new RuntimeResourcePool.ResolvedRequest(
                "{\"customerId\":\"customer-42\",\"name\":\"accepted\"}", null, List.of());
        resourcePool.observe(cleanForm,
                request("POST", "/orders", "customerId=customer-42&name=accepted"),
                response(201, "{\"id\":\"order-42\"}"),
                resolved);

        ServiceData fuzzedForm = ServiceData.builder().relativePath("/orders").contractPath("/orders")
                .payload("{\"customerId\":\"generated\",\"name\":\"mutated\"}").originalPayload(original)
                .mutationTarget(RequestTarget.body("name")).httpMethod(HttpMethod.POST)
                .contentType("application/x-www-form-urlencoded").build();

        String baseline = resourcePool.applySuccessfulRequestBaseline(fuzzedForm);

        Assertions.assertThat(baseline)
                .contains("\"customerId\":\"customer-42\"", "\"name\":\"mutated\"")
                .doesNotContain("\"customerId\":\"generated\"");
    }

    @Test
    void shouldNotReplaceCleanBaselineWithSuccessfulFuzzedRequest() {
        enableResourceReuse();
        String original = "{\"country\":\"generated\",\"name\":\"generated\"}";
        ServiceData clean = bodyData("/customers", HttpMethod.POST, original, original);
        resourcePool.observe(clean, request("POST", "/customers",
                        "{\"country\":\"DE\",\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzed = ServiceData.builder().relativePath("/customers").contractPath("/customers")
                .payload("{\"country\":\"XX\",\"name\":\"mutated\"}").originalPayload(original)
                .mutationTarget(RequestTarget.body("name")).httpMethod(HttpMethod.POST)
                .contentType("application/json").build();
        resourcePool.observe(fuzzed, request("POST", "/customers", fuzzed.getPayload()),
                response(201, "{\"id\":\"customer-43\"}"));
        ServiceData later = bodyData("/customers", HttpMethod.POST, original, original);

        String result = resourcePool.applySuccessfulRequestBaseline(later);

        Assertions.assertThat(result).contains("\"country\":\"DE\"", "\"name\":\"accepted\"")
                .doesNotContain("mutated", "\"country\":\"XX\"");
    }

    @Test
    void shouldBypassSuccessfulBaselineWhenReplacementOrJsonProcessingIsDisabled() {
        enableResourceReuse();
        String original = "{\"name\":\"generated\"}";
        ServiceData clean = bodyData("/customers", HttpMethod.POST, original, original);
        resourcePool.observe(clean, request("POST", "/customers", "{\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData noReplacement = ServiceData.builder().relativePath("/customers").contractPath("/customers")
                .payload(original).originalPayload(original).httpMethod(HttpMethod.POST)
                .contentType("application/json").replaceRefData(false).build();
        ServiceData invalidJson = ServiceData.builder().relativePath("/customers").contractPath("/customers")
                .payload("not-json").originalPayload(original).httpMethod(HttpMethod.POST)
                .contentType("application/json").validJson(false).build();

        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(noReplacement)).isEqualTo(original);
        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(invalidJson)).isEqualTo("not-json");
    }

    @Test
    void shouldReuseIdsInQueryParameters() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData query = ServiceData.builder().relativePath("/orders")
                .payload("{\"customerId\":\"generated\"}").queryParams(Set.of("customerId"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(query, query.getPayload());

        Assertions.assertThat(result.payload()).contains("customer-42");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation ->
                Assertions.assertThat(correlation.getTargetLocation()).isEqualTo("query"));
    }

    @Test
    void shouldReuseNonIdentifierValuesInQueryParameters() {
        enableResourceReuse();
        resourcePool.observe(postData("/entries", "{}"), request("POST", "/entries", "{}"),
                response(201, "{\"locator\":\"issued-locator\"}"));
        ServiceData query = ServiceData.builder().relativePath("/entries")
                .payload("{\"locator\":\"generated\"}").queryParams(Set.of("locator"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(query, query.getPayload());

        Assertions.assertThat(result.payload()).contains("issued-locator").doesNotContain("generated");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation ->
                Assertions.assertThat(correlation.getTargetLocation()).isEqualTo("query"));
    }

    @Test
    void shouldUseLocationHeaderWhenResponseBodyDoesNotContainAnIdentifier() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"status\":\"created\"}")
                .headers(List.of(new KeyValuePair<>("Location", "http://localhost/customers/customer-from-location")))
                .build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-from-location");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation ->
                Assertions.assertThat(correlation.getSourceLocation()).isEqualTo("response.header.Location"));
    }

    @Test
    void shouldUseIdentifierFromRelativeLocationWithTrailingSlash() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"status\":\"created\"}")
                .headers(List.of(new KeyValuePair<>("Location", "/customers/customer-42/")))
                .build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-42").doesNotContain("generated");
    }

    @Test
    void shouldNotCorrelatePathParametersWhenUrlReplacementIsDisabled() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData data = ServiceData.builder()
                .relativePath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\"}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .replaceUrlParams(false)
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(data, data.getPayload());

        Assertions.assertThat(result.payload()).contains("generated");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldPreferNonFuzzedSuccessfulResourcesFromTheSameOperation() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"clean-customer\"}"));
        ServiceData fuzzedPost = ServiceData.builder().relativePath("/customers").payload("{}")
                .mutationTarget(RequestTarget.body("name")).httpMethod(HttpMethod.POST)
                .contentType("application/json").build();
        resourcePool.observe(fuzzedPost, request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"fuzzed-customer\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("clean-customer").doesNotContain("fuzzed-customer");
    }

    @Test
    void shouldPreferCleanResourcesOverAutomaticallyDetectedFuzzedResources() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"clean-customer\"}"));
        ServiceData fuzzedPost = ServiceData.builder().relativePath("/customers")
                .payload("{\"name\":\"mutated\"}").originalPayload("{\"name\":\"generated\"}")
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(fuzzedPost, request("POST", "/customers", fuzzedPost.getPayload()),
                response(201, "{\"id\":\"fuzzed-customer\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("clean-customer").doesNotContain("fuzzed-customer");
    }

    @Test
    void shouldPreferCleanResourcesOverMorePathAffineFuzzedResources() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"clean-customer\"}"));
        ServiceData fuzzedPost = ServiceData.builder().relativePath("/customers/{customerId}/orders")
                .payload("{\"name\":\"mutated\"}").mutationTarget(RequestTarget.body("name"))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(fuzzedPost, request("POST", "/customers/fuzzed-customer/orders", fuzzedPost.getPayload()),
                response(201, "{\"status\":\"created\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}/orders",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("clean-customer").doesNotContain("fuzzed-customer");
    }

    @Test
    void shouldReuseFuzzedResourceWhenNoCleanCandidateExists() {
        enableResourceReuse();
        ServiceData fuzzedPost = ServiceData.builder().relativePath("/customers/{customerId}/orders")
                .payload("{\"name\":\"mutated\"}").mutationTarget(RequestTarget.body("name"))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(fuzzedPost, request("POST", "/customers/fuzzed-customer/orders", fuzzedPost.getPayload()),
                response(201, "{\"status\":\"created\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}/orders",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("fuzzed-customer").doesNotContain("generated");
    }

    @Test
    void shouldTryUnpenalizedFuzzedCandidateAfterCleanCandidateFails() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"clean-customer\"}"));
        ServiceData fuzzedPost = ServiceData.builder().relativePath("/customers/{customerId}/orders")
                .payload("{\"name\":\"mutated\"}").mutationTarget(RequestTarget.body("name"))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(fuzzedPost, request("POST", "/customers/fuzzed-customer/orders", fuzzedPost.getPayload()),
                response(201, "{\"status\":\"created\"}"));
        ServiceData target = getData("/customers/{customerId}/orders", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest first = resourcePool.enrich(target, target.getPayload());

        resourcePool.observe(target, request("GET", "/customers/clean-customer/orders", first.payload()),
                response(404, "{}"), first);
        RuntimeResourcePool.ResolvedRequest second = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(first.payload()).contains("clean-customer");
        Assertions.assertThat(second.payload()).contains("fuzzed-customer").doesNotContain("clean-customer");
    }

    @ParameterizedTest
    @ValueSource(ints = {404, 409, 410, 422})
    void shouldTryAnotherCandidateAfterCorrelationFailure(int responseCode) {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-2\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest first = resourcePool.enrich(target, target.getPayload());

        resourcePool.observe(target, request("GET", "/customers/customer-2", first.payload()),
                response(responseCode, "{}"), first);
        RuntimeResourcePool.ResolvedRequest second = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(first.payload()).contains("customer-2");
        Assertions.assertThat(second.payload()).contains("customer-1").doesNotContain("customer-2");
    }

    @Test
    void shouldDiscardPendingFeedbackWhenARequestIsNotCompleted() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-2\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest abandoned = resourcePool.enrich(target, target.getPayload());

        resourcePool.discard(abandoned);
        resourcePool.observe(target, request("GET", "/customers/customer-2", abandoned.payload()),
                response(404, "{}"), abandoned);
        RuntimeResourcePool.ResolvedRequest next = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(abandoned.payload()).contains("customer-2");
        Assertions.assertThat(next.payload()).contains("customer-2").doesNotContain("customer-1");
    }

    @Test
    void shouldKeepUsingPenalizedCandidateWhenItIsTheOnlyMatch() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest first = resourcePool.enrich(target, target.getPayload());

        resourcePool.observe(target, request("GET", "/customers/customer-1", first.payload()),
                response(404, "{}"), first);
        RuntimeResourcePool.ResolvedRequest second = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(second.payload()).contains("customer-1").doesNotContain("generated");
    }

    @Test
    void shouldKeepCorrelationFeedbackSpecificToTheDestinationPath() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-2\"}"));
        ServiceData itemTarget = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest itemRequest = resourcePool.enrich(itemTarget, itemTarget.getPayload());
        resourcePool.observe(itemTarget, request("GET", "/customers/customer-2", itemRequest.payload()),
                response(404, "{}"), itemRequest);
        ServiceData ordersTarget = getData("/customers/{customerId}/orders", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest ordersRequest = resourcePool.enrich(ordersTarget, ordersTarget.getPayload());

        Assertions.assertThat(ordersRequest.payload()).contains("customer-2").doesNotContain("customer-1");
    }

    @Test
    void shouldNotPenalizeCorrelationsForIntentionalFuzzingFailures() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-2\"}"));
        ServiceData fuzzedTarget = ServiceData.builder().relativePath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\",\"filter\":\"invalid\"}")
                .originalPayload("{\"customerId\":\"generated\",\"filter\":\"valid\"}")
                .mutationTarget(RequestTarget.query("filter")).queryParams(Set.of("filter"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
        RuntimeResourcePool.ResolvedRequest fuzzedRequest = resourcePool.enrich(fuzzedTarget, fuzzedTarget.getPayload());
        resourcePool.observe(fuzzedTarget, request("GET", "/customers/customer-2", fuzzedRequest.payload()),
                response(422, "{}"), fuzzedRequest);
        ServiceData cleanTarget = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest cleanRequest = resourcePool.enrich(cleanTarget, cleanTarget.getPayload());

        Assertions.assertThat(cleanRequest.payload()).contains("customer-2").doesNotContain("customer-1");
    }

    @Test
    void shouldRecoverCandidateConfidenceAfterSuccessfulReuse() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest failedRequest = resourcePool.enrich(target, target.getPayload());
        resourcePool.observe(target, request("GET", "/customers/customer-1", failedRequest.payload()),
                response(404, "{}"), failedRequest);
        RuntimeResourcePool.ResolvedRequest successfulRequest = resourcePool.enrich(target, target.getPayload());
        resourcePool.observe(target, request("GET", "/customers/customer-1", successfulRequest.payload()),
                response(200, "{\"id\":\"customer-1\"}"), successfulRequest);
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-2\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("customer-1").doesNotContain("customer-2");
    }

    @Test
    void shouldPreferCandidateWithTheSamePrimitiveType() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":42}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"newer-string-id\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":999}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("\"customerId\":42").doesNotContain("newer-string-id");
    }

    @Test
    void shouldPreferCandidateWithTheSameUuidShape() {
        enableResourceReuse();
        String uuid = "123e4567-e89b-12d3-a456-426614174000";
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"" + uuid + "\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"newer-generic-id\"}"));
        ServiceData target = getData("/customers/{customerId}",
                "{\"customerId\":\"00000000-0000-0000-0000-000000000000\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains(uuid).doesNotContain("newer-generic-id");
    }

    @Test
    void shouldPreferCandidateWithTheSameNumericStringShape() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"12345\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"newer-generic-id\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"99999\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("12345").doesNotContain("newer-generic-id");
    }

    @Test
    void shouldKeepGenericStringTargetsPermissive() {
        enableResourceReuse();
        String newerUuid = "123e4567-e89b-12d3-a456-426614174000";
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"older-generic-id\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"" + newerUuid + "\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains(newerUuid).doesNotContain("older-generic-id");
    }

    @Test
    void shouldKeepUsingTypeMismatchWhenItIsTheOnlyCandidate() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"string-id\"}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":999}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("string-id").doesNotContain("999");
    }

    @Test
    void shouldPreferCompatibleFuzzedCandidateOverIncompatibleCleanCandidate() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"clean-string-id\"}"));
        ServiceData fuzzedPost = ServiceData.builder().relativePath("/customers")
                .payload("{\"name\":\"mutated\"}").mutationTarget(RequestTarget.body("name"))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(fuzzedPost, request("POST", "/customers", fuzzedPost.getPayload()),
                response(201, "{\"id\":42}"));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":999}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("\"customerId\":42").doesNotContain("clean-string-id");
    }

    @Test
    void shouldPreferResourceFamilyMatchOverGenericPathAffinity() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"id\":\"order-1\"}"));
        resourcePool.observe(postData("/api/customers", "{}"), request("POST", "/api/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        ServiceData target = getData("/api/orders/{id}", "{\"id\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("order-1").doesNotContain("customer-1");
    }

    @Test
    void shouldKeepUsingGenericIdentifierWhenItIsTheOnlyCandidate() {
        enableResourceReuse();
        resourcePool.observe(postData("/api/customers", "{}"), request("POST", "/api/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        ServiceData target = getData("/api/orders/{id}", "{\"id\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("customer-1").doesNotContain("generated");
    }

    @Test
    void shouldPreferSemanticallyQualifiedFuzzedCandidateOverGenericCleanCandidate() {
        enableResourceReuse();
        resourcePool.observe(postData("/api/customers", "{}"), request("POST", "/api/customers", "{}"),
                response(201, "{\"id\":\"clean-customer\"}"));
        ServiceData fuzzedPost = ServiceData.builder().relativePath("/orders")
                .payload("{\"name\":\"mutated\"}").mutationTarget(RequestTarget.body("name"))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        resourcePool.observe(fuzzedPost, request("POST", "/orders", fuzzedPost.getPayload()),
                response(201, "{\"id\":\"fuzzed-order\"}"));
        ServiceData target = getData("/api/orders/{id}", "{\"id\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("fuzzed-order").doesNotContain("clean-customer");
    }

    @Test
    void shouldTryUnpenalizedGenericCandidateAfterQualifiedCandidateFails() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"id\":\"order-1\"}"));
        resourcePool.observe(postData("/api/customers", "{}"), request("POST", "/api/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        ServiceData target = getData("/api/orders/{id}", "{\"id\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest first = resourcePool.enrich(target, target.getPayload());

        resourcePool.observe(target, request("GET", "/api/orders/order-1", first.payload()),
                response(404, "{}"), first);
        RuntimeResourcePool.ResolvedRequest second = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(first.payload()).contains("order-1");
        Assertions.assertThat(second.payload()).contains("customer-1").doesNotContain("order-1");
    }

    @Test
    void shouldPreferTheLessPenalizedCandidateAfterAllCandidatesFail() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"id\":\"order-1\"}"));
        resourcePool.observe(postData("/api/customers", "{}"), request("POST", "/api/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        ServiceData target = getData("/api/orders/{id}", "{\"id\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest first = resourcePool.enrich(target, target.getPayload());
        resourcePool.observe(target, request("GET", "/api/orders/order-1", first.payload()),
                response(404, "{}"), first);
        RuntimeResourcePool.ResolvedRequest second = resourcePool.enrich(target, target.getPayload());
        resourcePool.observe(target, request("GET", "/api/orders/customer-1", second.payload()),
                response(404, "{}"), second);
        RuntimeResourcePool.ResolvedRequest third = resourcePool.enrich(target, target.getPayload());
        resourcePool.observe(target, request("GET", "/api/orders/order-1", third.payload()),
                response(404, "{}"), third);

        RuntimeResourcePool.ResolvedRequest fourth = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(first.payload()).contains("order-1");
        Assertions.assertThat(second.payload()).contains("customer-1");
        Assertions.assertThat(third.payload()).contains("order-1");
        Assertions.assertThat(fourth.payload()).contains("customer-1").doesNotContain("order-1");
    }

    @Test
    void shouldKeepRelatedFieldsBoundToTheSameResourceInstance() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"customerId\":\"customer-A\",\"customerExternalId\":\"external-A\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"customerId\":\"customer-B\"}"));
        ServiceData target = postData("/orders",
                "{\"customerExternalId\":\"generated-external\",\"customerId\":\"generated-customer\"}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("external-A", "customer-A").doesNotContain("customer-B");
    }

    @Test
    void shouldLetCompatibilityOverrideRequestScopedBinding() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"customerId\":\"customer-A\",\"customerExternalId\":\"external-A\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"customerId\":42}"));
        ServiceData target = postData("/orders",
                "{\"customerExternalId\":\"generated-external\",\"customerId\":999}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(target, target.getPayload());

        Assertions.assertThat(result.payload()).contains("external-A", "\"customerId\":42")
                .doesNotContain("\"customerId\":\"customer-A\"");
    }

    @Test
    void shouldKeepCollectionEtagSeparateFromItemResources() {
        enableResourceReuse();
        CatsResponse collection = CatsResponse.builder().responseCode(200)
                .body("[{\"id\":\"customer-1\"},{\"id\":\"customer-2\"}]")
                .headers(List.of(new KeyValuePair<>("ETag", "\"collection-version\""))).build();
        ServiceData collectionGet = getData("/customers", "{}");
        resourcePool.observe(collectionGet, request("GET", "/customers", "{}"), collection);
        ServiceData itemTarget = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest itemRequest = resourcePool.enrich(itemTarget, itemTarget.getPayload());

        RuntimeResourcePool.ResolvedHeaders itemHeaders = resourcePool.enrichHeaders(itemTarget,
                List.of(new KeyValuePair<>("If-Match", "generated")), itemRequest);
        RuntimeResourcePool.ResolvedHeaders collectionHeaders = resourcePool.enrichHeaders(collectionGet,
                List.of(new KeyValuePair<>("If-None-Match", "generated")));

        Assertions.assertThat(itemHeaders.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("generated"));
        Assertions.assertThat(collectionHeaders.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("\"collection-version\""));
    }

    @Test
    void shouldReusePathAndEtagFromSuccessfulHeadResponse() {
        enableResourceReuse();
        ServiceData head = ServiceData.builder().relativePath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\"}").httpMethod(HttpMethod.HEAD)
                .contentType("application/json").build();
        CatsResponse response = CatsResponse.builder().responseCode(200).body("")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-7\""))).build();
        resourcePool.observe(head, request("HEAD", "/customers/customer-42", ""), response);
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedRequest correlated = resourcePool.enrich(target, target.getPayload());
        RuntimeResourcePool.ResolvedHeaders headers = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "generated")), correlated);

        Assertions.assertThat(correlated.payload()).contains("customer-42").doesNotContain("generated");
        Assertions.assertThat(headers.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("\"version-7\""));
    }

    @Test
    void shouldReuseEtagForConditionalRequestHeaders() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-42\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-7\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "generated"),
                        new KeyValuePair<>("If-None-Match", "generated")));

        Assertions.assertThat(result.headers()).extracting(KeyValuePair::getValue)
                .containsExactly("\"version-7\"", "\"version-7\"");
        Assertions.assertThat(result.correlations()).extracting(ResourceCorrelation::getTargetField)
                .containsExactlyInAnyOrder("If-Match", "If-None-Match");
    }

    @Test
    void shouldReuseConditionalHeaderFromTheCorrelatedPathResource() {
        enableResourceReuse();
        CatsResponse firstCreated = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-1\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-1\""))).build();
        CatsResponse secondCreated = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-2\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-2\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), firstCreated);
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), secondCreated);
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest failed = resourcePool.enrich(target, target.getPayload());
        resourcePool.observe(target, request("GET", "/customers/customer-2", failed.payload()),
                response(404, "{}"), failed);
        RuntimeResourcePool.ResolvedRequest correlated = resourcePool.enrich(target, target.getPayload());

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "generated")), correlated);

        Assertions.assertThat(correlated.payload()).contains("customer-1").doesNotContain("customer-2");
        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("\"version-1\""));
    }

    @Test
    void shouldReuseConditionalHeaderFromLeafResourceOnNestedPathWithMultipleCorrelatedPathParameters() {
        enableResourceReuse();
        CatsResponse createdCustomer = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-1\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"customer-etag\""))).build();
        CatsResponse createdOrder = CatsResponse.builder().responseCode(201).body("{\"id\":\"order-9\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"order-etag\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), createdCustomer);
        resourcePool.observe(postData("/customers/{customerId}/orders", "{}"),
                request("POST", "/customers/customer-1/orders", "{}"), createdOrder);

        ServiceData nestedGet = getData("/customers/{customerId}/orders/{orderId}",
                "{\"customerId\":\"generated-customer\",\"orderId\":\"generated-order\"}");
        RuntimeResourcePool.ResolvedRequest correlated = resourcePool.enrich(nestedGet, nestedGet.getPayload());
        RuntimeResourcePool.ResolvedHeaders headers = resourcePool.enrichHeaders(nestedGet,
                List.of(new KeyValuePair<>("If-Match", "generated")), correlated);

        Assertions.assertThat(correlated.payload()).contains("customer-1", "order-9");
        Assertions.assertThat(headers.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("\"order-etag\""));
    }

    @Test
    void shouldNotMixAConditionalHeaderFromAnotherPathResource() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-1\"}"));
        CatsResponse secondCreated = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-2\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-2\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), secondCreated);
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest failed = resourcePool.enrich(target, target.getPayload());
        resourcePool.observe(target, request("GET", "/customers/customer-2", failed.payload()),
                response(404, "{}"), failed);
        RuntimeResourcePool.ResolvedRequest correlated = resourcePool.enrich(target, target.getPayload());

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "generated")), correlated);

        Assertions.assertThat(correlated.payload()).contains("customer-1").doesNotContain("customer-2");
        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("generated"));
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldNotGuessConditionalHeaderWithoutAPathResourceBinding() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-42\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-7\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"explicit-customer\"}");
        RuntimeResourcePool.ResolvedRequest unbound = new RuntimeResourcePool.ResolvedRequest(
                target.getPayload(), target.getPathParamsPayload(), List.of());

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "generated")), unbound);

        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("generated"));
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldReuseExactVersionResponseHeader() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-42\"}")
                .headers(List.of(new KeyValuePair<>("X-Resource-Version", "17"))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("X-Resource-Version", "generated")));

        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("17"));
    }

    @Test
    void shouldPreserveDeliberatelyFuzzedConditionalHeader() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-42\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-7\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);
        ServiceData target = ServiceData.builder().relativePath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\"}").mutationTarget(RequestTarget.header("If-Match"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "fuzzed")));

        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("fuzzed"));
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldMergePrefixHeaderMutationWithCorrelatedEtag() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-42\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-7\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);
        ServiceData target = ServiceData.builder().relativePath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\"}").mutationTarget(RequestTarget.header("If-Match"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "  generated")));

        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("  \"version-7\""));
        Assertions.assertThat(result.correlations()).hasSize(1);
    }

    @Test
    void shouldPreserveExplicitlySuppliedConditionalHeader() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-42\"}")
                .headers(List.of(new KeyValuePair<>("ETag", "\"version-7\""))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);
        ReflectionTestUtils.setField(filesArguments, "headers",
                Map.of("/customers/{customerId}", Map.of("If-Match", "explicit")));
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("If-Match", "explicit")));

        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("explicit"));
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldNotReuseUnselectedSensitiveResponseHeaders() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"id\":\"customer-42\"}")
                .headers(List.of(new KeyValuePair<>("Set-Cookie", "session=secret"))).build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);
        ServiceData target = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");

        RuntimeResourcePool.ResolvedHeaders result = resourcePool.enrichHeaders(target,
                List.of(new KeyValuePair<>("Set-Cookie", "generated")));

        Assertions.assertThat(result.headers()).singleElement().satisfies(header ->
                Assertions.assertThat(header.getValue()).isEqualTo("generated"));
    }

    @Test
    void shouldUseContentLocationAsResourceIdentifierFallback() {
        enableResourceReuse();
        CatsResponse created = CatsResponse.builder().responseCode(201).body("{\"status\":\"created\"}")
                .headers(List.of(new KeyValuePair<>("Content-Location", "http://localhost/customers/customer-42")))
                .build();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), created);

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(
                getData("/customers/{customerId}", "{\"customerId\":\"generated\"}"),
                "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-42").doesNotContain("generated");
    }

    @Test
    void shouldCorrelateParentIdsButNotOwnIdsWhenPostingSubresources() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData orderPost = ServiceData.builder()
                .relativePath("/customers/{customerId}/orders")
                .contractPath("/customers/{customerId}/orders")
                .payload("{\"id\":\"new-order\",\"customerId\":\"generated\"}")
                .pathParamsPayload("{\"customerId\":\"generated\"}")
                .queryParams(Set.of())
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(orderPost, orderPost.getPayload());

        Assertions.assertThat(result.payload()).contains("\"id\":\"new-order\"", "customer-42");
        Assertions.assertThat(result.pathParamsPayload()).contains("customer-42");
        Assertions.assertThat(result.correlations()).extracting(ResourceCorrelation::getTargetField)
                .containsExactlyInAnyOrder("customerId", "customerId");
    }

    @Test
    void shouldBindPathParametersBeforeBodyFieldsToKeepSameResourceInstance() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":42,\"externalId\":\"ext-42\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"not-an-int\",\"externalId\":\"ext-string\"}"));

        ServiceData updateCustomer = ServiceData.builder()
                .relativePath("/customers/{customerId}")
                .contractPath("/customers/{customerId}")
                .payload("{\"externalId\":\"generated\"}")
                .pathParamsPayload("{\"customerId\":999}")
                .queryParams(Set.of())
                .httpMethod(HttpMethod.PUT)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(updateCustomer, updateCustomer.getPayload());

        Assertions.assertThat(result.pathParamsPayload()).contains("\"customerId\":42");
        Assertions.assertThat(result.payload()).contains("\"externalId\":\"ext-42\"")
                .doesNotContain("ext-string");
    }

    @Test
    void shouldUseNestedFieldSemanticsAndPreserveTheCreatedResourcesOwnId() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData orderPost = postData("/orders",
                "{\"order\":{\"id\":\"new-order\"},\"customer\":{\"id\":\"generated\"}}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(orderPost, orderPost.getPayload());

        Assertions.assertThat(result.payload()).contains("new-order", "customer-42").doesNotContain("generated");
        Assertions.assertThat(result.correlations()).singleElement().satisfies(correlation -> {
            Assertions.assertThat(correlation.getTargetField()).isEqualTo("customer#id");
            Assertions.assertThat(correlation.getTargetLocation()).isEqualTo("body");
        });
    }

    @Test
    void shouldPreserveOwnPostUuidAndGuidFieldsWhileCorrelatingForeignIdentifiers() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"orderUuid\":\"existing-order-uuid\",\"orderGuid\":\"existing-order-guid\"}"));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"customerUuid\":\"customer-uuid-42\"}"));

        ServiceData orderPost = postData("/orders",
                "{\"orderUuid\":\"new-order-uuid\",\"order\":{\"guid\":\"new-order-guid\"},\"customerUuid\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(orderPost, orderPost.getPayload());

        Assertions.assertThat(result.payload())
                .contains("\"orderUuid\":\"new-order-uuid\"", "\"guid\":\"new-order-guid\"", "\"customerUuid\":\"customer-uuid-42\"")
                .doesNotContain("existing-order-uuid", "existing-order-guid");
    }

    @Test
    void shouldMatchNestedIdsToTheirQualifiedResponseFields() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"customerId\":\"customer-42\",\"orderId\":\"order-99\"}"));
        ServiceData invoicePost = postData("/invoices",
                "{\"customer\":{\"id\":\"generated-customer\"},\"order\":{\"id\":\"generated-order\"}}");

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(invoicePost, invoicePost.getPayload());

        Assertions.assertThat(result.payload()).contains("customer-42", "order-99")
                .doesNotContain("generated-customer", "generated-order");
        Assertions.assertThat(result.correlations()).extracting(ResourceCorrelation::getTargetField)
                .containsExactlyInAnyOrder("customer#id", "order#id");
    }

    @Test
    void shouldMergeCorrelationWithPrefixMutation() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzedData = ServiceData.builder()
                .relativePath("/customers/{customerId}")
                .contractPath("/customers/{customerId}")
                .payload("{\"customerId\":\"  fuzzed\"}")
                .queryParams(Set.of())
                .mutationTarget(RequestTarget.path("customerId"))
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(fuzzedData, fuzzedData.getPayload());

        Assertions.assertThat(result.payload()).contains("  customer-42");
        Assertions.assertThat(result.correlations()).hasSize(1);
    }

    @Test
    void shouldNotOverrideReplacementMutation() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzedData = ServiceData.builder()
                .relativePath("/customers/{customerId}")
                .contractPath("/customers/{customerId}")
                .payload("{\"customerId\":\"invalid-id\"}")
                .queryParams(Set.of())
                .mutationTarget(RequestTarget.path("customerId"))
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(fuzzedData, fuzzedData.getPayload());

        Assertions.assertThat(result.payload()).contains("invalid-id").doesNotContain("customer-42");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldNotOverrideTypedPathMutation() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzedData = ServiceData.builder()
                .relativePath("/customers/{customerId}")
                .contractPath("/customers/{customerId}")
                .payload("{\"customerId\":\"invalid-id\"}")
                .pathParamsPayload("{\"customerId\":\"invalid-id\"}")
                .queryParams(Set.of())
                .mutationTarget(RequestTarget.path("customerId"))
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(fuzzedData, fuzzedData.getPayload());

        Assertions.assertThat(result.pathParamsPayload()).contains("invalid-id").doesNotContain("customer-42");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldAutomaticallyPreserveIdentifierMutationsFromSimpleExecutors() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzedData = ServiceData.builder()
                .relativePath("/customers/{customerId}")
                .payload("{\"customerId\":\"attacker-controlled-id\"}")
                .originalPayload("{\"customerId\":\"original-id\"}")
                .queryParams(Set.of())
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(fuzzedData, fuzzedData.getPayload());

        Assertions.assertThat(result.payload()).contains("attacker-controlled-id").doesNotContain("customer-42");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldAutomaticallyMergePrefixMutationsFromSimpleExecutors() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzedData = ServiceData.builder()
                .relativePath("/customers/{customerId}")
                .payload("{\"customerId\":\"  original-id\"}")
                .originalPayload("{\"customerId\":\"original-id\"}")
                .queryParams(Set.of())
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(fuzzedData, fuzzedData.getPayload());

        Assertions.assertThat(result.payload()).contains("  customer-42");
        Assertions.assertThat(result.correlations()).hasSize(1);
    }

    @Test
    void shouldPreserveIdentifierMutationsInAnyArrayElement() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData fuzzedData = ServiceData.builder()
                .relativePath("/orders")
                .payload("{\"customers\":[{\"customerId\":\"original-1\"},{\"customerId\":\"mutated\"}]}")
                .originalPayload("{\"customers\":[{\"customerId\":\"original-1\"},{\"customerId\":\"original-2\"}]}")
                .queryParams(Set.of())
                .httpMethod(HttpMethod.PUT)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(fuzzedData, fuzzedData.getPayload());

        Assertions.assertThat(result.payload()).contains("original-1", "mutated").doesNotContain("customer-42");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldLetExplicitReferenceDataWin() {
        enableResourceReuse();
        ReflectionTestUtils.setField(filesArguments, "refData",
                Map.of("/customers/{customerId}", Map.of("customerId", "explicit-customer")));
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));

        ServiceData data = getData("/customers/{customerId}", "{\"customerId\":\"explicit-customer\"}");
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(data, data.getPayload());

        Assertions.assertThat(result.payload()).contains("explicit-customer").doesNotContain("customer-42");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldCaptureSafeLocationDataFromTruncatedSuccessfulResponse() {
        enableResourceReuse();
        CatsResponse truncated = CatsResponse.builder().responseCode(201).body("partial")
                .bodyTruncated(true)
                .headers(List.of(new KeyValuePair<>("Location", "http://localhost/customers/customer-42")))
                .build();

        resourcePool.observe(postData("/customers", "{\"name\":\"accepted\"}"),
                request("POST", "/customers", "{\"name\":\"accepted\"}"), truncated);
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("customer-42").doesNotContain("generated");
    }

    @Test
    void shouldInvalidateResourceAfterTruncatedSuccessfulDelete() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/customers/{customerId}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        CatsResponse truncated = CatsResponse.builder().responseCode(204).body("partial").bodyTruncated(true).build();

        resourcePool.observe(delete, request("DELETE", "/customers/customer-42", "{}"), truncated);
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("generated");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldInvalidateSuccessfulBaselinesContainingADeletedIdentifier() {
        enableResourceReuse();
        String original = "{\"customerId\":\"generated\",\"name\":\"generated\"}";
        ServiceData order = bodyData("/orders", HttpMethod.POST, original, original);
        resourcePool.observe(order, request("POST", "/orders",
                        "{\"customerId\":\"customer-42\",\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"order-42\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/customers/{customerId}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();

        resourcePool.observe(delete, request("DELETE", "/customers/customer-42", "{}"), response(204, ""));
        String result = resourcePool.applySuccessfulRequestBaseline(
                bodyData("/orders", HttpMethod.POST, original, original));

        Assertions.assertThat(result).isEqualTo(original);
    }

    @Test
    void shouldNotInvalidateBaselineWhenDeletedIdMatchesNonIdentifierFieldValue() {
        enableResourceReuse();
        String original = "{\"customerId\":\"generated\",\"quantity\":99}";
        ServiceData order = bodyData("/orders", HttpMethod.POST, original, original);
        resourcePool.observe(order, request("POST", "/orders",
                        "{\"customerId\":\"customer-42\",\"quantity\":1}"),
                response(201, "{\"id\":\"order-42\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/items/{id}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();

        resourcePool.observe(delete, request("DELETE", "/items/1", "{}"), response(204, ""));
        String result = resourcePool.applySuccessfulRequestBaseline(
                bodyData("/orders", HttpMethod.POST, original, original));

        Assertions.assertThat(result).contains("\"customerId\":\"customer-42\"", "\"quantity\":1");
    }

    @Test
    void shouldInvalidateResourceDeletedByIdentifierQueryParameter() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/customers")
                .payload("{\"customerId\":\"customer-42\"}").queryParams(Set.of("customerId"))
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();

        resourcePool.observe(delete,
                request("DELETE", "/customers?customerId=customer-42", delete.getPayload()), response(204, ""));
        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("generated");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldInvalidateResourceAfterSuccessfulDelete() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/customers/{customerId}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        resourcePool.observe(delete, request("DELETE", "/customers/customer-42", "{}"), response(204, "{}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("generated");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @Test
    void shouldInvalidateQualifiedResourceIdWhenDeletedViaGenericPathParameter() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"customerId\":\"customer-42\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/customers/{id}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        resourcePool.observe(delete, request("DELETE", "/customers/customer-42", "{}"), response(204, "{}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/customers/{customerId}",
                "{\"customerId\":\"generated\"}"), "{\"customerId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("generated").doesNotContain("customer-42");
        Assertions.assertThat(result.correlations()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"merchantId,voucherId", "voucherId,merchantId"})
    void shouldKeepParentResourceWhenDeletingByMultipleIdentifierQueryParametersInAnyOrder(String first, String second) {
        enableResourceReuse();
        resourcePool.observe(postData("/merchants", "{}"), request("POST", "/merchants", "{}"),
                response(201, "{\"merchantId\":\"M1\"}"));
        resourcePool.observe(postData("/vouchers", "{}"), request("POST", "/vouchers", "{}"),
                response(201, "{\"voucherId\":\"V1\",\"merchantId\":\"M1\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/vouchers").contractPath("/vouchers").payload("{}")
                .queryParams(new LinkedHashSet<>(List.of(first, second))).httpMethod(HttpMethod.DELETE).build();

        resourcePool.observe(delete, request("DELETE", "/vouchers?merchantId=M1&voucherId=V1", "{}"), response(204, ""));

        Assertions.assertThat(resourcePool.hasLiveResourceFor("/merchants/{merchantId}")).isTrue();
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/vouchers/{voucherId}")).isFalse();
    }

    @Test
    void shouldEvictLeafResourceWithoutParentValuesButKeepParentOnNestedPathDelete() {
        enableResourceReuse();
        resourcePool.observe(postData("/merchants", "{}"), request("POST", "/merchants", "{}"),
                response(201, "{\"merchantId\":\"M1\"}"));
        resourcePool.observe(postData("/vouchers", "{}"), request("POST", "/vouchers", "{}"),
                response(201, "{\"voucher\":\"V1\"}"));
        ServiceData delete = ServiceData.builder().relativePath("/merchants/{merchantId}/vouchers/{voucher}")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}").payload("{}").httpMethod(HttpMethod.DELETE).build();

        resourcePool.observe(delete, request("DELETE", "/merchants/M1/vouchers/V1", "{}"), response(204, ""));

        Assertions.assertThat(resourcePool.hasLiveResourceFor("/merchants/{merchantId}")).isTrue();
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/vouchers/{voucher}")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"merchantId", "voucher"})
    void shouldNotCaptureResourcesFromGetWithAnyFuzzedPathParameter(String fuzzedParameter) {
        enableResourceReuse();
        ServiceData fuzzedGet = ServiceData.builder().relativePath("/merchants/{merchantId}/vouchers/{voucher}")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}").httpMethod(HttpMethod.GET)
                .mutationTargets(Set.of(RequestTarget.path(fuzzedParameter)))
                .payload("{\"merchantId\":\"m-1\",\"voucher\":\"VCH-1\"}").queryParams(Set.of()).build();

        resourcePool.observe(fuzzedGet, request("GET", "/merchants/m-1/vouchers/VCH-1", "{}"),
                response(200, "{\"merchantId\":\"m-1\",\"voucher\":\"VCH-ECHO\"}"));

        Assertions.assertThat(resourcePool.hasLiveResourceFor("/merchants/{merchantId}")).isFalse();
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/merchants/{merchantId}/vouchers/{voucher}")).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"voucher", "voucherId"})
    void shouldPreferPostStringIdentifierOverGetDigitStringForSubResourcePathParameter(String parameter) {
        enableResourceReuse();
        resourcePool.observe(postData("/merchants/{merchantId}/vouchers", "{}"),
                request("POST", "/merchants/m-1/vouchers", "{}"),
                response(201, "{\"%s\":\"VCH-ALPHA-999\"}".formatted(parameter)));
        resourcePool.observe(getData("/merchants/{merchantId}/vouchers", "{}"),
                request("GET", "/merchants/m-1/vouchers", "{}"),
                response(200, "[{\"%s\":\"9999888877776666\"}]".formatted(parameter)));
        String statesPath = "/merchants/{merchantId}/vouchers/{%s}/states".formatted(parameter);
        ServiceData putState = ServiceData.builder().relativePath(statesPath).contractPath(statesPath)
                .httpMethod(HttpMethod.PUT).contentType("application/json")
                .pathParamsPayload("{\"merchantId\":\"m-1\",\"%s\":\"11223344556677\"}".formatted(parameter))
                .payload("{\"state\":\"ACTIVE\"}").build();

        Assertions.assertThat(resourcePool.enrich(putState, putState.getPayload()).pathParamsPayload())
                .contains("\"%s\":\"VCH-ALPHA-999\"".formatted(parameter));
    }

    @Test
    void shouldReportPathParameterWithoutCapturedValueAndFailingProducer() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{\"name\":\"x\"}"), request("POST", "/customers", "{\"name\":\"x\"}"),
                response(400, "{}"));
        resourcePool.observe(getData("/customers/{customerId}", "{\"customerId\":\"generated\"}"),
                request("GET", "/customers/generated", "{\"customerId\":\"generated\"}"), response(404, "{}"));
        resourcePool.observe(getData("/customers/{customerId}", "{\"customerId\":\"generated\"}"),
                request("GET", "/customers/generated", "{\"customerId\":\"generated\"}"), response(404, "{}"));

        Assertions.assertThat(resourcePool.unresolvedOperations()).singleElement().satisfies(operation -> {
            Assertions.assertThat(operation.outcome().path()).isEqualTo("/customers/{customerId}");
            Assertions.assertThat(operation.outcome().method()).isEqualTo(HttpMethod.GET);
            Assertions.assertThat(operation.outcome().requests()).isEqualTo(2);
            Assertions.assertThat(operation.outcome().successes()).isZero();
            Assertions.assertThat(operation.outcome().statusCodes()).containsExactly(Map.entry(404, 2));
            Assertions.assertThat(operation.parameters()).singleElement().satisfies(parameter -> {
                Assertions.assertThat(parameter.target()).isEqualTo(new RequestTarget(RequestTarget.Location.PATH, "customerId"));
                Assertions.assertThat(parameter.reason()).isEqualTo(RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED);
                Assertions.assertThat(parameter.producer()).isNotNull();
                Assertions.assertThat(parameter.producer().path()).isEqualTo("/customers");
                Assertions.assertThat(parameter.producer().method()).isEqualTo(HttpMethod.POST);
                Assertions.assertThat(parameter.producer().successes()).isZero();
                Assertions.assertThat(parameter.producer().statusCodes()).containsExactly(Map.entry(400, 1));
            });
        });
    }

    @Test
    void shouldReportCapturedValuesThatAlwaysReturnNotFound() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        resourcePool.observe(getData("/customers/{customerId}", "{\"customerId\":\"generated\"}"),
                request("GET", "/customers/customer-42", "{\"customerId\":\"customer-42\"}"), response(404, "{}"));

        Assertions.assertThat(resourcePool.unresolvedOperations()).singleElement().satisfies(operation ->
                Assertions.assertThat(operation.parameters()).singleElement().satisfies(parameter -> {
                    Assertions.assertThat(parameter.reason()).isEqualTo(RuntimeResourcePool.UnresolvedReason.CAPTURED_VALUES_NOT_FOUND);
                    Assertions.assertThat(parameter.producer().successes()).isEqualTo(1);
                }));
    }

    @Test
    void shouldReportUnresolvedBodyIdentifier() {
        enableResourceReuse();
        String payload = "{\"customerId\":\"generated\",\"quantity\":1}";
        resourcePool.observe(postData("/orders", payload), request("POST", "/orders", payload), response(422, "{}"));

        Assertions.assertThat(resourcePool.unresolvedOperations()).singleElement().satisfies(operation -> {
            Assertions.assertThat(operation.outcome().method()).isEqualTo(HttpMethod.POST);
            Assertions.assertThat(operation.parameters()).singleElement().satisfies(parameter -> {
                Assertions.assertThat(parameter.target()).isEqualTo(RequestTarget.body("customerId"));
                Assertions.assertThat(parameter.reason()).isEqualTo(RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED);
                Assertions.assertThat(parameter.producer()).isNull();
            });
        });
    }

    @Test
    void shouldLinkUnresolvedBodyIdentifierToFailingCollectionProducer() {
        enableResourceReuse();
        resourcePool.observe(postData("/customers", "{\"name\":\"Alice\"}"),
                request("POST", "/customers", "{\"name\":\"Alice\"}"), response(400, "{}"));
        String payload = "{\"customerId\":\"generated\",\"quantity\":1}";
        resourcePool.observe(postData("/orders", payload), request("POST", "/orders", payload), response(422, "{}"));

        Assertions.assertThat(resourcePool.unresolvedOperations())
                .filteredOn(op -> op.outcome().path().equals("/orders"))
                .singleElement()
                .satisfies(operation -> Assertions.assertThat(operation.parameters()).singleElement().satisfies(parameter -> {
                    Assertions.assertThat(parameter.target()).isEqualTo(RequestTarget.body("customerId"));
                    Assertions.assertThat(parameter.reason()).isEqualTo(RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED);
                    Assertions.assertThat(parameter.producer()).isNotNull();
                    Assertions.assertThat(parameter.producer().path()).isEqualTo("/customers");
                    Assertions.assertThat(parameter.producer().method()).isEqualTo(HttpMethod.POST);
                    Assertions.assertThat(parameter.producer().statusCodes()).containsExactly(Map.entry(400, 1));
                }));
    }

    @Test
    void shouldNotReportOperationsThatSucceededAtLeastOnce() {
        enableResourceReuse();
        ServiceData get = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        resourcePool.observe(get, request("GET", "/customers/generated", "{}"), response(404, "{}"));
        resourcePool.observe(get, request("GET", "/customers/generated", "{}"), response(200, "{\"id\":\"generated\"}"));

        Assertions.assertThat(resourcePool.unresolvedOperations()).isEmpty();
    }

    @Test
    void shouldIgnoreFuzzedPathOverriddenAndSkippedHeaderRequestsInDiagnostics() {
        enableResourceReuse();
        ServiceData fuzzed = ServiceData.builder().relativePath("/customers/{customerId}").contractPath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\"}").queryParams(Set.of()).httpMethod(HttpMethod.GET)
                .contentType("application/json").mutationTarget(new RequestTarget(RequestTarget.Location.PATH, "customerId")).build();
        ServiceData overriddenPath = ServiceData.builder().relativePath("/customers/123").contractPath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\"}").queryParams(Set.of()).httpMethod(HttpMethod.GET)
                .contentType("application/json").build();
        ServiceData skippedHeaders = ServiceData.builder().relativePath("/customers/{customerId}").contractPath("/customers/{customerId}")
                .payload("{\"customerId\":\"generated\"}").queryParams(Set.of()).httpMethod(HttpMethod.GET)
                .skippedHeaders(Set.of("Authorization")).contentType("application/json").build();

        resourcePool.observe(fuzzed, request("GET", "/customers/generated", "{}"), response(404, "{}"));
        resourcePool.observe(overriddenPath, request("GET", "/customers/123", "{}"), response(404, "{}"));
        resourcePool.observe(skippedHeaders, request("GET", "/customers/generated", "{}"), response(401, "{}"));

        Assertions.assertThat(resourcePool.unresolvedOperations()).isEmpty();
    }

    @Test
    void shouldKnowWhenAnOperationSucceededWithAnUnmodifiedRequest() {
        enableResourceReuse();
        ServiceData get = getData("/customers", "{}");
        ServiceData fuzzedGet = ServiceData.builder().relativePath("/customers").contractPath("/customers").payload("{}")
                .queryParams(Set.of()).httpMethod(HttpMethod.GET).contentType("application/json")
                .mutationTarget(RequestTarget.body("name")).build();

        resourcePool.observe(get, request("GET", "/customers", "{}"), response(500, "{}"));
        resourcePool.observe(fuzzedGet, request("GET", "/customers", "{}"), response(200, "[]"));
        Assertions.assertThat(resourcePool.hasSucceededWithUnmodifiedRequest("/customers", HttpMethod.GET)).isFalse();

        resourcePool.observe(get, request("GET", "/customers", "{}"), response(200, "[]"));
        Assertions.assertThat(resourcePool.hasSucceededWithUnmodifiedRequest("/customers", HttpMethod.GET)).isTrue();
        Assertions.assertThat(resourcePool.hasSucceededWithUnmodifiedRequest("/customers", HttpMethod.POST)).isFalse();
        Assertions.assertThat(resourcePool.hasSucceededWithUnmodifiedRequest("/other", HttpMethod.GET)).isFalse();
    }

    @Test
    void shouldNotKnowSuccessesWhenReuseIsDisabled() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", false);
        resourcePool.observe(getData("/customers", "{}"), request("GET", "/customers", "{}"), response(200, "[]"));

        Assertions.assertThat(resourcePool.hasSucceededWithUnmodifiedRequest("/customers", HttpMethod.GET)).isFalse();
    }

    @Test
    void shouldNotReportOperationsFailingOnlyWithAuthErrors() {
        enableResourceReuse();
        ServiceData get = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        resourcePool.observe(get, request("GET", "/customers/generated", "{}"), response(401, "{}"));
        resourcePool.observe(get, request("GET", "/customers/generated", "{}"), response(403, "{}"));
        Assertions.assertThat(resourcePool.unresolvedOperations()).isEmpty();

        resourcePool.observe(get, request("GET", "/customers/generated", "{}"), response(404, "{}"));
        Assertions.assertThat(resourcePool.unresolvedOperations()).hasSize(1);
    }

    @Test
    void shouldNotReportParametersSuppliedThroughUrlParams() {
        enableResourceReuse();
        ReflectionTestUtils.setField(filesArguments, "params", List.of("customerId:supplied"));
        filesArguments.loadURLParams();

        resourcePool.observe(getData("/customers/{customerId}", "{\"customerId\":\"generated\"}"),
                request("GET", "/customers/supplied", "{}"), response(404, "{}"));

        Assertions.assertThat(resourcePool.unresolvedOperations()).isEmpty();
    }

    @Test
    void shouldNotRecordDiagnosticsWhenReuseIsDisabledAndClearThemOnReset() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", false);
        ServiceData get = getData("/customers/{customerId}", "{\"customerId\":\"generated\"}");
        resourcePool.observe(get, request("GET", "/customers/generated", "{}"), response(404, "{}"));
        Assertions.assertThat(resourcePool.unresolvedOperations()).isEmpty();

        enableResourceReuse();
        resourcePool.observe(get, request("GET", "/customers/generated", "{}"), response(404, "{}"));
        Assertions.assertThat(resourcePool.unresolvedOperations()).hasSize(1);

        resourcePool.clear();
        Assertions.assertThat(resourcePool.unresolvedOperations()).isEmpty();
    }

    @Test
    void shouldTreatNumericallyEqualPathValuesAsNotReplaced() {
        enableResourceReuse();
        resourcePool.observe(getData("/customers/{customerId}", "{\"customerId\":42.0}"),
                request("GET", "/customers/42", "{}"), response(404, "{}"));

        Assertions.assertThat(resourcePool.unresolvedOperations()).singleElement().satisfies(operation ->
                Assertions.assertThat(operation.parameters()).singleElement().satisfies(parameter ->
                        Assertions.assertThat(parameter.reason()).isEqualTo(RuntimeResourcePool.UnresolvedReason.NO_VALUE_CAPTURED)));
    }

    @Test
    void shouldBoundSuccessfulExchangesAndKeepOnlyRelevantHeaders() {
        enableResourceReuse();
        ServiceData get = getData("/items/{id}", "{\"id\":\"generated\"}");
        for (int i = 0; i < 7; i++) {
            resourcePool.observe(get, request("GET", "/items/" + i, "{}"), CatsResponse.builder()
                    .responseCode(200).body("{\"id\":\"" + i + "\"}")
                    .headers(List.of(new KeyValuePair<>("ETag", "\"version-" + i + "\""),
                            new KeyValuePair<>("Location", "/items/" + i),
                            new KeyValuePair<>("Authorization", "secret"))).build());
        }
        Assertions.assertThat(resourcePool.successfulExchanges("/items/{id}", HttpMethod.GET))
                .extracting(RuntimeResourcePool.SuccessfulExchange::url)
                .containsExactly("http://localhost/items/3", "http://localhost/items/4",
                        "http://localhost/items/5", "http://localhost/items/6");
        Assertions.assertThat(resourcePool.successfulExchanges("/items/{id}", HttpMethod.GET).getLast().etag())
                .isEqualTo("\"version-6\"");
        Assertions.assertThat(resourcePool.successfulExchanges("/items/{id}", HttpMethod.GET).getLast().toString())
                .doesNotContain("secret");
        resourcePool.clear();
        Assertions.assertThat(resourcePool.successfulExchanges("/items/{id}", HttpMethod.GET)).isEmpty();
    }

    @Test
    void shouldNotStoreFuzzedOrTruncatedExchanges() {
        enableResourceReuse();
        ServiceData fuzzedGet = ServiceData.builder().relativePath("/items/{id}").contractPath("/items/{id}")
                .payload("{\"id\":\"generated\"}").queryParams(Set.of()).httpMethod(HttpMethod.GET)
                .contentType("application/json").mutationTarget(RequestTarget.path("id")).build();
        resourcePool.observe(fuzzedGet, request("GET", "/items/fuzzed", "{}"), response(200, "{}"));
        resourcePool.observe(getData("/items/{id}", "{\"id\":\"generated\"}"),
                request("GET", "/items/1", "{}"), CatsResponse.builder().responseCode(200)
                        .body("{}").bodyTruncated(true).build());
        Assertions.assertThat(resourcePool.successfulExchanges("/items/{id}", HttpMethod.GET)).isEmpty();
    }

    @Test
    void shouldCorrelateWrapperResponseIdRolePrefixedIdsAndPortuguesePlurals() {
        enableResourceReuse();
        resourcePool.observe(postData("/api/v1/airports", "{}"), request("POST", "/api/v1/airports", "{}"),
                response(200, "{\"isSuccess\":true,\"response\":\"airport-uuid-1\"}"));
        resourcePool.observe(getData("/v1/hospitais/", "{}"), request("GET", "/v1/hospitais/", "{}"),
                response(200, "[{\"id\":\"hosp-1\"}]"));

        ServiceData createFlight = postData("/api/v1/flights",
                "{\"fromAirportId\":\"gen-from\",\"toAirportId\":\"gen-to\"}");
        RuntimeResourcePool.ResolvedRequest flightResult = resourcePool.enrich(createFlight, createFlight.getPayload());
        Assertions.assertThat(flightResult.payload()).contains("\"fromAirportId\":\"airport-uuid-1\"", "\"toAirportId\":\"airport-uuid-1\"");

        ServiceData getHospital = getData("/v1/hospitais/{hospital_id}", "{\"hospital_id\":\"gen-hosp\"}");
        RuntimeResourcePool.ResolvedRequest hospitalResult = resourcePool.enrich(getHospital, getHospital.getPayload());
        Assertions.assertThat(hospitalResult.payload()).contains("\"hospital_id\":\"hosp-1\"");
    }

    @Test
    void shouldReuseSiblingPostRequestFieldsAndSnakeOrCamelTokensAndAddresses() {
        enableResourceReuse();
        ServiceData register = postData("/api/v1/auth/user/register",
                "{\"email\":\"alice@example.com\",\"password\":\"S3cret!\",\"firstName\":\"Alice\"}");
        resourcePool.observe(register, request("POST", "/api/v1/auth/user/register", register.getPayload()),
                response(200, "{\"isSuccess\":true}"));

        ServiceData login = postData("/api/v1/auth/user/login",
                "{\"email\":\"generated@example.com\",\"password\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest loginResult = resourcePool.enrich(login, login.getPayload());
        Assertions.assertThat(loginResult.payload())
                .contains("\"email\":\"alice@example.com\"", "\"password\":\"S3cret!\"");

        resourcePool.observe(login, request("POST", "/api/v1/auth/user/login", loginResult.payload()),
                response(200, "{\"response\":{\"access_token\":\"jwt-access\",\"refreshToken\":\"jwt-refresh\"}}"));

        ServiceData logout = postData("/api/v1/auth/user/logout",
                "{\"access_token\":\"gen-a\",\"refresh_token\":\"gen-r\"}");
        RuntimeResourcePool.ResolvedRequest logoutResult = resourcePool.enrich(logout, logout.getPayload());
        Assertions.assertThat(logoutResult.payload())
                .contains("\"access_token\":\"jwt-access\"", "\"refresh_token\":\"jwt-refresh\"");
    }

    @Test
    void shouldExtractSingleObjectCollectionGetPrimitivesScalarPostIdAndScopeGenericDeletes() {
        enableResourceReuse();
        resourcePool.observe(getData("/api/users/me", "{}"), request("GET", "/api/users/me", "{}"),
                response(200, "{\"id\":1,\"username\":\"alice_user\"}"));
        resourcePool.observe(postData("/api/todos", "{}"), request("POST", "/api/todos", "{}"),
                response(201, "{\"id\":1,\"title\":\"task\"}"));
        resourcePool.observe(postData("/deploy", "{}"), request("POST", "/deploy", "{}"),
                response(200, "0x90f8bf6a479f320ead074411a4b0e7944ea8c9c1"));

        ServiceData deleteTodo = ServiceData.builder().relativePath("/api/todos/{id}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        resourcePool.observe(deleteTodo, request("DELETE", "/api/todos/1?id=1", "{}"), response(200, "{}"));

        ServiceData userProfile = getData("/api/users/{username}/profile", "{\"username\":\"generated\"}");
        Assertions.assertThat(resourcePool.enrich(userProfile, userProfile.getPayload()).payload())
                .contains("\"username\":\"alice_user\"");

        ServiceData contractCall = getData("/{contractAddress}/name", "{\"contractAddress\":\"generated\"}");
        Assertions.assertThat(resourcePool.enrich(contractCall, contractCall.getPayload()).payload())
                .contains("0x90f8bf6a479f320ead074411a4b0e7944ea8c9c1");
    }

    @Test
    void shouldExtractPrimitiveCollectionArrayWithResourceScopedAliasesAndCorrelateAbbreviationsAndCodes() {
        enableResourceReuse();
        resourcePool.observe(getData("/countries", "{}"), request("GET", "/countries", "{}"),
                response(200, "[\"Norway\",\"Sweden\"]"));
        resourcePool.observe(getData("/v2/all", "{}"), request("GET", "/v2/all", "{}"),
                response(200, "[{\"alpha2Code\":\"NO\",\"currencies\":[{\"code\":\"NOK\",\"name\":\"Norwegian krone\"},{\"code\":\"SEK\",\"name\":\"Swedish krona\"}],\"languages\":[\"no\"]}]"));

        ServiceData createNews = postData("/news", "{\"country\":\"generated\",\"text\":\"hello\"}");
        Assertions.assertThat(resourcePool.enrich(createNews, createNews.getPayload()).payload())
                .contains("\"country\":\"Norway\"");

        ServiceData unrelatedItem = getData("/items/{id}", "{\"id\":\"generated\"}");
        Assertions.assertThat(resourcePool.enrich(unrelatedItem, unrelatedItem.getPayload()).payload())
                .contains("\"id\":\"generated\"");

        ServiceData byAlphaCode = getData("/v2/alpha/{alphacode}", "{\"alphacode\":\"gen\"}");
        Assertions.assertThat(resourcePool.enrich(byAlphaCode, byAlphaCode.getPayload()).payload())
                .contains("\"alphacode\":\"NO\"");

        ServiceData byCurrency = getData("/v2/currency/{currency}", "{\"currency\":\"gen\"}");
        Assertions.assertThat(resourcePool.enrich(byCurrency, byCurrency.getPayload()).payload())
                .contains("\"currency\":\"NOK\"");

        ServiceData byLang = getData("/v2/lang/{lang}", "{\"lang\":\"gen\"}");
        Assertions.assertThat(resourcePool.enrich(byLang, byLang.getPayload()).payload())
                .contains("\"lang\":\"no\"");

        Assertions.assertThat(ResourceSemanticNaming.semanticAliases("$[].code", "code"))
                .doesNotContain("");
        Assertions.assertThat(ResourceSemanticNaming.semanticAliases("$.ipv4", "ipv4"))
                .containsExactly("ipv4");
        Assertions.assertThat(ResourceSemanticNaming.semanticAliases("$.s3Bucket", "s3Bucket"))
                .containsExactly("s3bucket");
        Assertions.assertThat(ResourceSemanticNaming.semanticAliases("$.base64Data", "base64Data"))
                .containsExactly("base64data");
        Assertions.assertThat(ResourceSemanticNaming.semanticAliases("$.ipv4Address", "ipv4Address"))
                .containsExactly("ipv4address");

        // Negative cases: postalCode must not correlate with languages[].code or currencies[].code,
        // and top-level envelope 'code' must remain metadata.
        ServiceData createAddress = postData("/addresses", "{\"postalCode\":\"generated-zip\",\"promoCode\":\"generated-promo\"}");
        String enrichedAddress = resourcePool.enrich(createAddress, createAddress.getPayload()).payload();
        Assertions.assertThat(enrichedAddress)
                .contains("\"postalCode\":\"generated-zip\"", "\"promoCode\":\"generated-promo\"");
        Assertions.assertThat(ResourceSemanticNaming.isMetadataKey("code")).isTrue();
        Assertions.assertThat(ResourceSemanticNaming.isCorrelatableHeader("X-Correlation-Id")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.isCorrelatableHeader("X-Idempotency-Key")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.isCorrelatableHeader("X-Request-Id")).isFalse();

        // Hyphenated collection /billing-plans with tail-word identifier planId must not infer 'name' as key
        ServiceData listPlans = getData("/billing-plans", "{}");
        resourcePool.observe(listPlans,
                request("GET", "/billing-plans", "{}"),
                response(200,
                        "{\"items\":[{\"planId\":\"plan_01m5mr4szb916cwmjy9xwebafh\",\"name\":\"Plan-Alpha\",\"planType\":\"FIXED\"}," +
                                "{\"planId\":\"plan_01m5mr4t2sdgc1dh48am7amgz2\",\"name\":\"Plan-Beta\",\"planType\":\"METERED\"}]}"));
        ServiceData deletePlan = ServiceData.builder()
                .relativePath("/billing-plans/{planId}")
                .contractPath("/billing-plans/{planId}")
                .httpMethod(HttpMethod.DELETE)
                .pathParamsPayload("{\"planId\":\"placeholder\"}")
                .payload("{\"planId\":\"placeholder\"}")
                .build();
        RuntimeResourcePool.ResolvedRequest resolvedDelete = resourcePool.enrich(deletePlan, deletePlan.getPayload());
        Assertions.assertThat(resolvedDelete.payload())
                .contains("plan_01m5mr")
                .doesNotContain("Plan-Alpha");

        // OpenAPI discriminator property (planType) and single-value constant enum must never be overwritten
        ServiceData postMeteredPlan = ServiceData.builder()
                .relativePath("/billing-plans")
                .contractPath("/billing-plans")
                .httpMethod(HttpMethod.POST)
                .discriminatorFields(Set.of("plantype"))
                .enumValuesByField(Map.of("constantKind", Set.of("ONLY_KIND")))
                .payload("{\"planType\":\"METERED\",\"constantKind\":\"ONLY_KIND\",\"name\":\"Plan-new\"}")
                .originalPayload("{\"planType\":\"METERED\",\"constantKind\":\"ONLY_KIND\",\"name\":\"Plan-new\"}")
                .build();
        RuntimeResourcePool.ResolvedRequest resolvedPostPlan = resourcePool.enrich(postMeteredPlan, postMeteredPlan.getPayload());
        Assertions.assertThat(resolvedPostPlan.payload())
                .contains("\"planType\":\"METERED\"", "\"constantKind\":\"ONLY_KIND\"");

        // After a fuzzed DELETE deletes one of the 2 plans on /billing-plans/{planId}, the last remaining active plan
        // is reserved for HappyPath DELETE (no declared mutation) rather than consumed by another fuzzed DELETE.
        resourcePool.observe(deletePlan,
                request("DELETE", "http://localhost:8080/billing-plans/plan_01m5mr4t2sdgc1dh48am7amgz2", resolvedDelete.payload()),
                response(204, ""), resolvedDelete);
        ServiceData fuzzedDeletePlan = ServiceData.builder()
                .relativePath("/billing-plans/{planId}")
                .contractPath("/billing-plans/{planId}")
                .httpMethod(HttpMethod.DELETE)
                .mutationTargets(Set.of(RequestTarget.header("Cats-Fuzzy-Header")))
                .pathParamsPayload("{\"planId\":\"placeholder\"}")
                .payload("{\"planId\":\"placeholder\"}")
                .build();
        Assertions.assertThat(resourcePool.enrich(fuzzedDeletePlan, fuzzedDeletePlan.getPayload()).payload())
                .contains("\"planId\":\"plan_01m5mr4szb916cwmjy9xwebafh\"");
        Assertions.assertThat(resourcePool.enrich(deletePlan, deletePlan.getPayload()).payload())
                .contains("\"planId\":\"plan_01m5mr4szb916cwmjy9xwebafh\"");
    }

    @Test
    void shouldScoreNameSimilarityInferCollectionKeysAndApplyFeedbackInFreshPool() {
        enableResourceReuse();
        TargetField langTarget = new TargetField("lang", "lang", RequestTarget.Location.PATH, ValueShape.STRING);
        StoredValue langValue = new StoredValue("en", "response.body.$[].code", Set.of("code", "language"));
        Assertions.assertThat(ResourceSemanticNaming.nameSimilarity(langValue, "/check", langTarget, Set.of("language")))
                .isEqualTo(100);
        Assertions.assertThat(ResourceSemanticNaming.nameSimilarity(langValue, "/check", langTarget, Set.of("languages")))
                .isEqualTo(90);
        Assertions.assertThat(ResourceSemanticNaming.nameSimilarity(langValue, "/check", langTarget, Set.of("lang")))
                .isEqualTo(50);

        // Prefix guards: user ↛ username, and 3-char cat ↛ category
        StoredValue usernameValue = new StoredValue("alice", "response.body.$.username", Set.of("username"));
        TargetField userTarget = new TargetField("user", "user", RequestTarget.Location.PATH, ValueShape.STRING);
        Assertions.assertThat(ResourceSemanticNaming.nameSimilarity(usernameValue, "/users/{user}", userTarget, Set.of("user")))
                .isZero();
        StoredValue categoryValue = new StoredValue("books", "response.body.$.category", Set.of("category"));
        TargetField catTarget = new TargetField("cat", "cat", RequestTarget.Location.PATH, ValueShape.STRING);
        Assertions.assertThat(ResourceSemanticNaming.nameSimilarity(categoryValue, "/items/{cat}", catTarget, Set.of("cat")))
                .isZero();

        // inferObjectArrayKeyField negative cases: unique numbers, single item, wrapper segments, own id vs foreign ownerId
        JsonObject numItem1 = JsonUtils.parseAsJsonElement("{\"name\":\"Alice Smith\",\"age\":30}").getAsJsonObject();
        JsonObject numItem2 = JsonUtils.parseAsJsonElement("{\"name\":\"Bob Jones\",\"age\":41}").getAsJsonObject();
        Assertions.assertThat(ResourceValueExtractor.inferObjectArrayKeyField(List.of(numItem1, numItem2), "people")).isEmpty();

        JsonObject singleItem = JsonUtils.parseAsJsonElement("{\"name\":\"x\",\"code\":\"abc\"}").getAsJsonObject();
        Assertions.assertThat(ResourceValueExtractor.inferObjectArrayKeyField(List.of(singleItem), "currencies")).isEmpty();

        JsonObject fkItem1 = JsonUtils.parseAsJsonElement("{\"ownerId\":1,\"code\":\"NOK\",\"name\":\"Norwegian krone\"}").getAsJsonObject();
        JsonObject fkItem2 = JsonUtils.parseAsJsonElement("{\"ownerId\":2,\"code\":\"SEK\",\"name\":\"Swedish krona\"}").getAsJsonObject();
        Assertions.assertThat(ResourceValueExtractor.inferObjectArrayKeyField(List.of(fkItem1, fkItem2), "currencies")).contains("code");
        Assertions.assertThat(ResourceValueExtractor.inferObjectArrayKeyField(List.of(fkItem1, fkItem2), "content")).isEmpty();

        JsonObject ownId1 = JsonUtils.parseAsJsonElement("{\"currencyId\":1,\"code\":\"NOK\"}").getAsJsonObject();
        JsonObject ownId2 = JsonUtils.parseAsJsonElement("{\"currencyId\":2,\"code\":\"SEK\"}").getAsJsonObject();
        Assertions.assertThat(ResourceValueExtractor.inferObjectArrayKeyField(List.of(ownId1, ownId2), "currencies")).isEmpty();

        // Collection key inference on GET /languages, prefix survival in alternativePathParameterValue, and 400 feedback
        ServiceData listLanguages = getData("/languages", "{}");
        resourcePool.observe(listLanguages, request("GET", "/languages", "{}"), response(200,
                "[{\"name\":\"English (US)\",\"code\":\"en\",\"longCode\":\"en-US\"}," +
                        "{\"name\":\"German (Germany)\",\"code\":\"de\",\"longCode\":\"de-DE\"}]"));
        ServiceData checkByLang = getData("/check/{lang}", "{\"lang\":\"generated\"}");
        RuntimeResourcePool.ResolvedRequest firstAttempt = resourcePool.enrich(checkByLang, checkByLang.getPayload());
        Assertions.assertThat(firstAttempt.payload()).contains("\"lang\":\"de\"");

        // Bug 1 check: prefix-matched candidate survives alternativePathParameterValue
        Assertions.assertThat(resourcePool.alternativePathParameterValue("/check/{lang}", "lang", "de"))
                .contains("en");

        // Single-target 400 feedback on an unmutated baseline request demotes 'de' and switches to 'en'
        resourcePool.observe(checkByLang, request("GET", "/check/de", firstAttempt.payload()),
                response(400, "{\"error\":\"unsupported\"}"), firstAttempt);
        RuntimeResourcePool.ResolvedRequest secondAttempt = resourcePool.enrich(checkByLang, checkByLang.getPayload());
        Assertions.assertThat(secondAttempt.payload()).contains("\"lang\":\"en\"");
    }

    @Test
    void shouldEnrichQuicklyWithFullResourcePoolAndSkipNonCorrelatableHeaders() {
        enableResourceReuse();
        StringBuilder props = new StringBuilder();
        for (int f = 1; f <= 30; f++) {
            props.append(",\"field").append(f).append("\":\"value").append(f).append("\"");
        }
        for (int i = 1; i <= 500; i++) {
            String body = "{\"id\":\"item-" + i + "\"" + props + "}";
            ServiceData post = postData("/items", body);
            resourcePool.observe(post, request("POST", "/items", body), response(201, body));
        }

        ServiceData consumer = postData("/orders", "{\"itemId\":\"gen\",\"notes\":\"text\",\"count\":3}");
        List<KeyValuePair<String, Object>> headers = List.of(
                new KeyValuePair<>("Accept", "application/json"),
                new KeyValuePair<>("User-Agent", "cats"),
                new KeyValuePair<>("Content-Type", "application/json"),
                new KeyValuePair<>("X-Trace", "trace-1"));

        long startNanos = System.nanoTime();
        RuntimeResourcePool.ResolvedRequest enriched = null;
        for (int r = 0; r < 20; r++) {
            enriched = resourcePool.enrich(consumer, consumer.getPayload());
            resourcePool.enrichHeaders(consumer, headers, enriched);
        }
        double avgMs = (System.nanoTime() - startNanos) / 1_000_000.0 / 20.0;

        Assertions.assertThat(enriched.payload()).contains("\"itemId\":\"item-500\"");
        Assertions.assertThat(avgMs).isLessThan(10.0);
    }

    @Test
    void shouldRetainPostResourcesAcrossRepeatedFuzzedCollectionGetsAndCorrelateSingularizedAndDateTimeNamedIds() {
        enableResourceReuse();
        ServiceData createCustomer = postData("/customers", "{\"name\":\"Alice\"}");
        resourcePool.observe(createCustomer, request("POST", "/customers", "{\"name\":\"Alice\"}"),
                response(201, "{\"id\":\"cust-1\",\"name\":\"Alice\"}"));

        // 11 fuzzed 50-item GET /products responses (550 items total) must not evict POST /customers
        StringBuilder items = new StringBuilder("[");
        for (int i = 1; i <= 50; i++) {
            if (i > 1) {
                items.append(',');
            }
            items.append("{\"id\":\"prod-").append(i).append("\",\"name\":\"Product ").append(i).append("\"}");
        }
        items.append(']');
        String productsJson = items.toString();
        for (int round = 0; round < 11; round++) {
            ServiceData fuzzedGet = bodyData("/products", HttpMethod.GET,
                    "{\"filter\":\"orig\"}", "{\"filter\":\"fuzzed-" + round + "\"}");
            resourcePool.observe(fuzzedGet, request("GET", "/products?filter=fuzzed-" + round, "{}"),
                    response(200, productsJson));
        }

        ServiceData createInvoice = postData("/invoices", "{\"customerId\":\"gen\"}");
        Assertions.assertThat(resourcePool.enrich(createInvoice, createInvoice.getPayload()).payload())
                .contains("\"customerId\":\"cust-1\"");

        // B.6: Singularization for purchases, orders, archives, movies, databases, releases, caches, sizes
        for (String[] pair : new String[][]{
                {"/purchases", "pur-1"}, {"/orders", "ord-1"}, {"/archives", "arc-1"},
                {"/movies", "mov-1"}, {"/databases", "db-1"}, {"/releases", "rel-1"},
                {"/caches", "cch-1"}, {"/sizes", "sz-1"}}) {
            ServiceData post = postData(pair[0], "{}");
            resourcePool.observe(post, request("POST", pair[0], "{}"),
                    response(201, "{\"id\":\"" + pair[1] + "\"}"));
        }
        ServiceData checkForeignKeys = postData("/audits",
                "{\"purchaseId\":\"g\",\"orderId\":\"g\",\"archiveId\":\"g\",\"movieId\":\"g\"," +
                        "\"databaseId\":\"g\",\"releaseId\":\"g\",\"cacheId\":\"g\",\"sizeId\":\"g\"}");
        String enrichedFks = resourcePool.enrich(checkForeignKeys, checkForeignKeys.getPayload()).payload();
        Assertions.assertThat(enrichedFks).contains(
                "\"purchaseId\":\"pur-1\"", "\"orderId\":\"ord-1\"", "\"archiveId\":\"arc-1\"",
                "\"movieId\":\"mov-1\"", "\"databaseId\":\"db-1\"", "\"releaseId\":\"rel-1\"",
                "\"cacheId\":\"cch-1\"", "\"sizeId\":\"sz-1\"");

        // B.7: candidateId, mandateId, updateId, runtimeId, lifetimeToken, and /candidates are not metadata
        for (String nonMeta : List.of("candidateId", "mandateId", "updateId", "runtimeId", "lifetimeToken", "candidate", "candidates", "mandate")) {
            Assertions.assertThat(ResourceSemanticNaming.isMetadataKey(nonMeta)).as(nonMeta).isFalse();
            Assertions.assertThat(ResourceSemanticNaming.isItemMetadataKey(nonMeta)).as(nonMeta).isFalse();
        }
        ServiceData listCandidates = getData("/candidates", "{}");
        resourcePool.observe(listCandidates, request("GET", "/candidates", "{}"),
                response(200, "[{\"code\":\"CAND-1\",\"name\":\"Jane Doe\"},{\"code\":\"CAND-2\",\"name\":\"John Roe\"}]"));
        ServiceData interview = postData("/interviews", "{\"candidate\":\"gen\"}");
        Assertions.assertThat(resourcePool.enrich(interview, interview.getPayload()).payload())
                .contains("\"candidate\":\"CAND-2\"");
    }

    @Test
    void shouldCorrelateForeignKeysWithRegularAndIeEsVeSingularPlurals() {
        enableResourceReuse();
        for (String resource : List.of("properties", "entities", "parties", "purchases", "archives", "movies", "caches")) {
            resourcePool.observe(postData("/" + resource, "{}"), request("POST", "/" + resource, "{}"),
                    response(201, "{\"id\":\"" + resource + "-1\"}"));
        }
        String payload = "{\"propertyId\":\"gen\",\"entityId\":\"gen\",\"partyId\":\"gen\",\"purchaseId\":\"gen\","
                + "\"archiveId\":\"gen\",\"movieId\":\"gen\",\"cacheId\":\"gen\"}";

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(postData("/bookings", payload), payload);

        Assertions.assertThat(JsonParser.parseString(result.payload()).getAsJsonObject().asMap())
                .extractingByKeys("propertyId", "entityId", "partyId", "purchaseId", "archiveId", "movieId", "cacheId")
                .extracting(JsonElement::getAsString)
                .containsExactly("properties-1", "entities-1", "parties-1", "purchases-1", "archives-1", "movies-1", "caches-1");
    }

    @Test
    void shouldReuseIeSingularPluralResourceIdForPathParameter() {
        enableResourceReuse();
        resourcePool.observe(postData("/properties", "{}"), request("POST", "/properties", "{}"),
                response(201, "{\"id\":\"properties-1\"}"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/properties/{propertyId}",
                "{\"propertyId\":\"generated\"}"), "{\"propertyId\":\"generated\"}");

        Assertions.assertThat(result.payload()).contains("properties-1");
    }

    @Test
    void shouldNotCorrelateObjectIdWithObjectiveForeignKey() {
        enableResourceReuse();
        resourcePool.observe(postData("/objects", "{}"), request("POST", "/objects", "{}"),
                response(201, "{\"id\":\"o-1\"}"));
        String payload = "{\"objectiveId\":\"gen\"}";

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(postData("/goals", payload), payload);

        Assertions.assertThat(result.payload()).contains("\"objectiveId\":\"gen\"");
    }

    @Test
    void shouldNotInferTemporalPropertyAsNaturalKeyOfCollectionItems() {
        enableResourceReuse();
        resourcePool.observe(getData("/languages", "{}"), request("GET", "/languages", "{}"),
                response(200, "[{\"name\":\"EnglishLanguage\",\"day\":\"2024-01-01\",\"code\":\"lang-english\"},"
                        + "{\"name\":\"GermanLanguage\",\"day\":\"2024-01-02\",\"code\":\"lang-german1\"}]"));

        RuntimeResourcePool.ResolvedRequest result = resourcePool.enrich(getData("/check/{lang}",
                "{\"lang\":\"gen\"}"), "{\"lang\":\"gen\"}");

        String resolved = JsonParser.parseString(result.payload()).getAsJsonObject().get("lang").getAsString();
        Assertions.assertThat(resolved).isIn("lang-english", "lang-german1");
    }

    @Test
    void shouldNotMergeDistinctOrdersThatShareTheSameNestedCustomerId() {
        enableResourceReuse();
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"invoiceId\":\"INV-1\",\"version\":1,\"page\":0,\"customer\":{\"id\":\"cust-shared\"}}"));
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"invoiceId\":\"INV-2\",\"version\":1,\"page\":0,\"customer\":{\"id\":\"cust-shared\"}}"));

        // Both invoices remain in the pool (not collapsed by shared nested customer.id),
        // and non-identifier values like version:1 or page:0 are not treated as known pool IDs.
        ServiceData payInvoice = postData("/payments", "{\"invoiceId\":\"gen\"}");
        Assertions.assertThat(resourcePool.enrich(payInvoice, payInvoice.getPayload()).payload())
                .contains("\"invoiceId\":\"INV-2\"");
        Assertions.assertThat(resourcePool.isKnownPoolValue("INV-1")).isTrue();
        Assertions.assertThat(resourcePool.isKnownPoolValue("INV-2")).isTrue();
        Assertions.assertThat(resourcePool.isKnownPoolValue("cust-shared")).isTrue();
        Assertions.assertThat(resourcePool.isKnownPoolValue(1)).isFalse();
        Assertions.assertThat(resourcePool.isKnownPoolValue(0)).isFalse();
        Assertions.assertThat(resourcePool.isKnownPoolValue("non-existent")).isFalse();
    }

    @Test
    void shouldExtractXmlIdentifiersKeyedMapIdentifiersAndEnrichRootScalarBody() {
        enableResourceReuse();
        ServiceData postMovieXml = postData("/movies", "<movie><title>Matrix</title></movie>");
        resourcePool.observe(postMovieXml, request("POST", "/movies", "<movie/>"),
                CatsResponse.builder().responseCode(201).body("<movie id=\"77\"><title>Matrix</title></movie>").build());

        ServiceData getMovie = getData("/movies/{id}", "{\"id\":999}");
        Assertions.assertThat(resourcePool.enrich(getMovie, getMovie.getPayload()).payload())
                .contains("\"id\":77");

        ServiceData createFeatures = postData("/features", "{}");
        resourcePool.observe(createFeatures, request("POST", "/features", "{}"),
                response(200, "{\"features\":{\"feat_alpha\":{\"enabled\":true}}}"));
        ServiceData getFeature = getData("/features/{featureId}", "{\"featureId\":\"gen\"}");
        Assertions.assertThat(resourcePool.enrich(getFeature, getFeature.getPayload()).payload())
                .contains("\"featureId\":\"feat_alpha\"");

        ServiceData enableMovie = postData("/movies/enable", "placeholder");
        RuntimeResourcePool.ResolvedRequest scalarEnriched = resourcePool.enrich(enableMovie, enableMovie.getPayload());
        Assertions.assertThat(scalarEnriched.payload()).isEqualTo("77");

        for (CatsResponse.ExceptionalResponse ex : CatsResponse.ExceptionalResponse.values()) {
            Assertions.assertThat(CatsResultFactory.createExceptionalResponse(ex, 120).message()).isNotBlank();
        }
        Assertions.assertThat(CatsResultFactory.createNotMatchingResponseSchema("200").message()).contains("200");
        Assertions.assertThat(CatsResultFactory.createNotFound().reason()).isEqualTo("Not found");
        Assertions.assertThat(CatsResultFactory.createUnexpectedBehaviour("401", "2XX").message()).contains("authentication");
    }

    @Test
    void shouldNeverReuseEmptyStringIntoPathParameterAndPreserveQuotesOnMultipartRootString() {
        enableResourceReuse();
        ServiceData postLink = postData("/file_links", "{\"link\":\"\"}");
        resourcePool.observe(postLink, request("POST", "/file_links", "{\"link\":\"\"}"),
                response(200, "{\"link\":\"\"}"));

        ServiceData updateLink = ServiceData.builder()
                .relativePath("/file_links/{link}")
                .contractPath("/file_links/{link}")
                .payload("{\"expires_at\":\"now\"}")
                .pathParamsPayload("{\"link\":\"fl_123\"}")
                .queryParams(Set.of())
                .httpMethod(HttpMethod.POST)
                .contentType("application/x-www-form-urlencoded")
                .build();
        RuntimeResourcePool.ResolvedRequest updated = resourcePool.enrich(updateLink, updateLink.getPayload());
        Assertions.assertThat(updated.pathParamsPayload()).contains("\"link\":\"fl_123\"");

        resourcePool.observe(postData("/uploads", "{}"), request("POST", "/uploads", "{}"),
                response(201, "{\"id\":\"UPLOAD-42\"}"));
        ServiceData uploadMultipart = ServiceData.builder()
                .relativePath("/uploads/enable")
                .contractPath("/uploads/enable")
                .payload("\"placeholder\"")
                .httpMethod(HttpMethod.POST)
                .contentType("multipart/form-data")
                .build();
        RuntimeResourcePool.ResolvedRequest multipartEnriched = resourcePool.enrich(uploadMultipart, uploadMultipart.getPayload());
        Assertions.assertThat(multipartEnriched.payload()).isEqualTo("\"UPLOAD-42\"");
    }

    @Test
    void shouldCoerceNumericStringResourceIdWhenSharedBetweenPathAndNumericBodyField() {
        enableResourceReuse();
        ServiceData postItem = postData("/mealplanner/dsky/shopping-list/items", "{\"id\":1}");
        resourcePool.observe(postItem, request("POST", "/mealplanner/dsky/shopping-list/items", "{\"id\":1}"),
                response(201, "{\"id\":\"424571\"}"));

        ServiceData deleteItem = ServiceData.builder()
                .relativePath("/mealplanner/{username}/shopping-list/items/{id}")
                .contractPath("/mealplanner/{username}/shopping-list/items/{id}")
                .payload("{\"username\":\"dsky\",\"id\":15678,\"hash\":\"abc\"}")
                .pathParams(Set.of("username", "id"))
                .queryParams(Set.of())
                .httpMethod(HttpMethod.DELETE)
                .contentType("application/json")
                .build();

        RuntimeResourcePool.ResolvedRequest enriched = resourcePool.enrich(deleteItem, deleteItem.getPayload());

        JsonObject obj = JsonParser.parseString(enriched.payload()).getAsJsonObject();
        Assertions.assertThat(obj.get("id").isJsonPrimitive()).isTrue();
        Assertions.assertThat(obj.get("id").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(obj.get("id").getAsLong()).isEqualTo(424571L);
    }

    @Test
    void shouldReportLiveResourcesForPathParameters() {
        enableResourceReuse();
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/customers")).isTrue();
        Assertions.assertThat(resourcePool.hasLiveResourceFor(null)).isTrue();
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/customers/{customerId}")).isFalse();

        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"),
                response(201, "{\"id\":\"customer-42\"}"));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/customers/{customerId}")).isTrue();

        ServiceData delete = ServiceData.builder().relativePath("/customers/{customerId}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        resourcePool.observe(delete, request("DELETE", "/customers/customer-42", "{}"), response(204, ""));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/customers/{customerId}")).isFalse();

        resourcePool.clear();
        resourcePool.observe(postData("/users", "{}"), request("POST", "/users", "{}"),
                response(201, "{\"id\":\"u-1\"}"));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/users/{id}/")).isTrue();
        ServiceData deleteUser = ServiceData.builder().relativePath("/users/{id}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        resourcePool.observe(deleteUser, request("DELETE", "/users/u-1", "{}"), response(204, ""));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/users/{id}")).isFalse();
        resourcePool.observe(postData("/users/register", "{}"), request("POST", "/users/register", "{}"),
                response(201, "{\"id\":\"u-2\"}"));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/users/{id}")).isTrue();

        resourcePool.clear();
        resourcePool.observe(postData("/users", "{}"), request("POST", "/users", "{}"),
                response(201, "{\"id\":\"u-1\"}"));
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"id\":\"o-1\",\"userId\":\"u-1\"}"));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/users/{id}")).isTrue();

        resourcePool.clear();
        resourcePool.observe(postData("/users", "{}"), request("POST", "/users", "{}"),
                response(201, "{\"id\":\"u-1\"}"));
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"),
                response(201, "{\"id\":\"o-1\"}"));
        resourcePool.observe(deleteUser, request("DELETE", "/users/u-1", "{}"), response(204, ""));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/users/{id}")).isFalse();

        resourcePool.clear();
        resourcePool.observe(postData("/users", "{}"), request("POST", "/users", "{}"),
                response(201, "{\"id\":\"u-1\"}"));
        resourcePool.observe(postData("/users/{userId}/orders", "{}"), request("POST", "/users/u-1/orders", "{}"),
                response(201, "{\"id\":\"o-1\"}"));
        resourcePool.observe(deleteUser, request("DELETE", "/users/u-1", "{}"), response(204, ""));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/users/{id}")).isFalse();

        resourcePool.clear();
        resourcePool.observe(postData("/users", "{}"), request("POST", "/users", "{}"),
                response(201, "{\"username\":\"alice\"}"));
        resourcePool.observe(postData("/users/{userId}/orders", "{}"), request("POST", "/users/u-1/orders", "{}"),
                response(201, "{\"id\":\"o-1\"}"));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/users/{id}")).isFalse();

        resourcePool.clear();
        resourcePool.observe(postData("/users/{userId}/vouchers", "{}"), request("POST", "/users/u-1/vouchers", "{}"),
                response(201, "{\"voucher\":\"VCH1234567890123\"}"));
        resourcePool.observe(postData("/users/{userId}/vouchers", "{}"), request("POST", "/users/u-1/vouchers", "{}"),
                response(201, "{\"voucher\":\"38bb85d3-15fd-4ca3-ab71-b7cb3daabcdc\"}"));
        Schema<?> suppliedVoucherSchema = new Schema<>().type("string").pattern("[A-Z0-9]+").minLength(14).maxLength(36);
        ServiceData postWithPattern = ServiceData.builder()
                .relativePath("/users/{userId}/vouchers/redeem")
                .contractPath("/users/{userId}/vouchers/redeem")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .payload("{\"voucher\":\"88845643923457865\"}")
                .originalPayload("{\"voucher\":\"88845643923457865\"}")
                .requestPropertyTypes(Map.of("voucher", suppliedVoucherSchema))
                .build();
        RuntimeResourcePool.ResolvedRequest patternResolved = resourcePool.enrich(postWithPattern, postWithPattern.getPayload());
        Assertions.assertThat(patternResolved.payload()).contains("\"voucher\":\"VCH1234567890123\"");
    }

    @Test
    void shouldPreferPostResponseStringIdentifierOverGetCollectionDigitStringWhenTargetExampleHasDigits() {
        enableResourceReuse();
        resourcePool.observe(postData("/merchants/{merchantId}/vouchers", "{\"customVoucher\":\"1111222233334444\"}"),
                request("POST", "/merchants/m-1/vouchers", "{\"customVoucher\":\"1111222233334444\"}"),
                response(201, "{\"voucher\":\"VCH-ALPHA-999\"}"));
        resourcePool.observe(getData("/merchants/{merchantId}/vouchers", "{}"),
                request("GET", "/merchants/m-1/vouchers", "{}"),
                response(200, "[{\"voucher\":\"9999888877776666\"}]"));

        ServiceData getVoucher = getData("/merchants/{merchantId}/vouchers/{voucher}",
                "{\"merchantId\":\"m-1\",\"voucher\":\"11223344556677\"}");
        RuntimeResourcePool.ResolvedRequest resolved = resourcePool.enrich(getVoucher, getVoucher.getPayload());

        Assertions.assertThat(resolved.payload()).contains("\"voucher\":\"VCH-ALPHA-999\"");

        resourcePool.clear();
        resourcePool.observe(postData("/merchants", "{}"), request("POST", "/merchants", "{}"),
                response(201, "{\"merchantId\":\"m-other\"}"));
        resourcePool.observe(postData("/merchants/{merchantId}/vouchers", "{}"),
                request("POST", "/merchants/m-1/vouchers", "{}"),
                response(201, "{\"voucher\":\"VCH-ALPHA-999\"}"));
        resourcePool.observe(postData("/merchants/{merchantId}/vouchers", "{}"),
                request("POST", "/merchants/m-1/vouchers", "{}"),
                response(201, "{\"voucher\":\"VCH-BETA-888\"}"));
        ServiceData deleteFirst = ServiceData.builder()
                .relativePath("/merchants/{merchantId}/vouchers/{voucher}")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}")
                .httpMethod(HttpMethod.DELETE)
                .payload("{\"merchantId\":\"m-1\",\"voucher\":\"VCH-BETA-888\"}")
                .build();
        RuntimeResourcePool.ResolvedRequest resolvedFirst = resourcePool.enrich(deleteFirst, deleteFirst.getPayload());
        resourcePool.observe(deleteFirst, request("DELETE", "http://localhost:8080/merchants/m-1/vouchers/VCH-BETA-888", resolvedFirst.payload()),
                response(204, ""), resolvedFirst);

        ServiceData headerMutatedDelete = ServiceData.builder()
                .relativePath("/merchants/{merchantId}/vouchers/{voucher}")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}")
                .httpMethod(HttpMethod.DELETE)
                .mutationTargets(Set.of(RequestTarget.header("X-Fuzz")))
                .payload("{\"merchantId\":\"m-1\",\"voucher\":\"placeholder\"}")
                .build();
        Assertions.assertThat(resourcePool.enrich(headerMutatedDelete, headerMutatedDelete.getPayload()).payload())
                .contains("\"voucher\":\"VCH-ALPHA-999\"");

        ServiceData pathMutatedDelete = ServiceData.builder()
                .relativePath("/merchants/{merchantId}/vouchers/{voucher}")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}")
                .httpMethod(HttpMethod.DELETE)
                .mutationTargets(Set.of(RequestTarget.path("merchantId")))
                .payload("{\"merchantId\":\"m-1-fuzzed\",\"voucher\":\"placeholder\"}")
                .build();
        RuntimeResourcePool.ResolvedRequest pathMutatedResolved = resourcePool.enrich(pathMutatedDelete, pathMutatedDelete.getPayload());
        Assertions.assertThat(pathMutatedResolved.payload())
                .contains("\"voucher\":\"VCH-ALPHA-999\"");
        resourcePool.observe(pathMutatedDelete, request("DELETE", "http://localhost:8080/merchants/m-1-fuzzed/vouchers/VCH-ALPHA-999", pathMutatedResolved.payload()),
                response(404, ""), pathMutatedResolved);

        Map<String, String> resolvedDeleteParams = resourcePool.resolvePathParameters(deleteFirst);
        Assertions.assertThat(resolvedDeleteParams)
                .containsEntry("merchantId", "m-1")
                .containsEntry("voucher", "VCH-ALPHA-999");

        String preResolvedDeletePayload = "{\"merchantId\":\"m-1\",\"voucher\":\"VCH-ALPHA-999\"}";
        RuntimeResourcePool.ResolvedRequest enrichedAfterResolvePathParams =
                resourcePool.enrich(deleteFirst, preResolvedDeletePayload);
        Assertions.assertThat(enrichedAfterResolvePathParams.payload())
                .isEqualTo("{\"merchantId\":\"m-1\",\"voucher\":\"VCH-ALPHA-999\"}");

        resourcePool.observe(pathMutatedDelete, request("DELETE", "http://localhost:8080/merchants/m-1-fuzzed/vouchers/VCH-ALPHA-999", pathMutatedResolved.payload()),
                response(204, ""), pathMutatedResolved);
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/merchants/{merchantId}/vouchers/{voucher}")).isFalse();
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/merchants/{merchantId}")).isTrue();

        ServiceData concreteRelativePathPost = ServiceData.builder()
                .relativePath("/merchants/fuzzed-owner/vouchers")
                .contractPath("/merchants/{merchantId}/vouchers")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .payload("{}")
                .originalPayload("{}")
                .build();
        resourcePool.observe(concreteRelativePathPost,
                request("POST", "http://localhost:8080/merchants/fuzzed-owner/vouchers", "{}"),
                response(201, "{\"voucher\":\"VCH-FROM-FUZZED-PATH\"}"));
        ServiceData deleteAfterFuzzedPost = ServiceData.builder()
                .relativePath("/merchants/{merchantId}/vouchers/{voucher}")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}")
                .httpMethod(HttpMethod.DELETE)
                .payload("{\"merchantId\":\"placeholder\",\"voucher\":\"placeholder\"}")
                .build();
        Assertions.assertThat(resourcePool.enrich(deleteAfterFuzzedPost, deleteAfterFuzzedPost.getPayload()).payload())
                .isEqualTo("{\"merchantId\":\"fuzzed-owner\",\"voucher\":\"VCH-FROM-FUZZED-PATH\"}");

        resourcePool.observe(getData("/merchants/{merchantId}/vouchers", "{}"),
                request("GET", "http://localhost:8080/merchants/fuzzed-owner/vouchers", "{}"),
                response(200, "[{\"voucher\":\"VCH-DEAD\",\"state\":\"DELETED\"},{\"voucher\":\"VCH-LIVE\",\"state\":\"ACTIVE\"}]"));
        Assertions.assertThat(resourcePool.enrich(deleteAfterFuzzedPost, deleteAfterFuzzedPost.getPayload()).payload())
                .isEqualTo("{\"merchantId\":\"fuzzed-owner\",\"voucher\":\"VCH-LIVE\"}");

        ServiceData putInactiveState = ServiceData.builder()
                .relativePath("/merchants/{merchantId}/vouchers/{voucher}/states")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}/states")
                .httpMethod(HttpMethod.PUT)
                .contentType("application/json")
                .payload("{\"state\":\"SUSPENDED\"}")
                .originalPayload("{\"state\":\"SUSPENDED\"}")
                .build();
        resourcePool.observe(putInactiveState,
                request("PUT", "http://localhost:8080/merchants/fuzzed-owner/vouchers/VCH-LIVE/states", "{\"state\":\"SUSPENDED\"}"),
                response(200, "{\"voucher\":\"VCH-LIVE\",\"state\":\"SUSPENDED\"}"));
        Assertions.assertThat(resourcePool.enrich(deleteAfterFuzzedPost, deleteAfterFuzzedPost.getPayload()).payload())
                .isEqualTo("{\"merchantId\":\"fuzzed-owner\",\"voucher\":\"VCH-FROM-FUZZED-PATH\"}");

        ServiceData fuzzedOwnerItemGet = ServiceData.builder()
                .relativePath("/merchants/{merchantId}/vouchers/{voucher}")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}")
                .httpMethod(HttpMethod.GET)
                .mutationTargets(Set.of(RequestTarget.path("merchantId")))
                .payload("{\"merchantId\":\"m-fuzzed\",\"voucher\":\"990327185245716670762\"}")
                .build();
        resourcePool.observe(fuzzedOwnerItemGet,
                request("GET", "http://localhost:8080/merchants/m-fuzzed/vouchers/990327185245716670762", "{}"),
                response(200, "{}"));
        ServiceData putVoucherState = ServiceData.builder()
                .relativePath("/merchants/{merchantId}/vouchers/{voucher}/states")
                .contractPath("/merchants/{merchantId}/vouchers/{voucher}/states")
                .httpMethod(HttpMethod.PUT)
                .pathParamsPayload("{\"merchantId\":\"placeholder\",\"voucher\":\"11223344556677\"}")
                .payload("{\"state\":\"ACTIVE\"}")
                .build();
        Assertions.assertThat(resourcePool.enrich(putVoucherState, putVoucherState.getPayload()).pathParamsPayload())
                .isEqualTo("{\"merchantId\":\"fuzzed-owner\",\"voucher\":\"VCH-FROM-FUZZED-PATH\"}");

        resourcePool.observe(postData("/clinics/{id}/inventory", "{}"),
                request("POST", "/clinics/3/inventory", "{}"),
                response(200, "{\"id\":\"prod-900\"}"));
        ServiceData transferAction = ServiceData.builder()
                .relativePath("/clinics/{id}/transfer/{productId}/confirm")
                .contractPath("/clinics/{id}/transfer/{productId}/confirm")
                .httpMethod(HttpMethod.POST)
                .pathParamsPayload("{\"id\":\"placeholder\",\"productId\":\"placeholder\"}")
                .payload("{\"quantity\":1}")
                .build();
        Assertions.assertThat(resourcePool.enrich(transferAction, transferAction.getPayload()).pathParamsPayload())
                .isEqualTo("{\"id\":\"3\",\"productId\":\"prod-900\"}");
    }

    @Test
    void shouldMergeNestedBaselineWithoutLosingIntentionalMutationsOrExistingFallbacks() {
        SuccessfulBaselineStore store = new SuccessfulBaselineStore();
        ServiceData baseData = ServiceData.builder()
                .relativePath("/orders")
                .contractPath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json; charset=UTF-8")
                .originalPayload("{\"a\":\"origA\",\"b\":\"origB\",\"arr\":[\"x\",\"y\"],\"nested\":{\"k\":\"v\"}}")
                .payload("{\"a\":\"origA\",\"b\":\"origB\",\"arr\":[\"x\",\"y\"],\"nested\":{\"k\":\"v\"}}")
                .build();
        store.store(baseData, "{\"a\":\"okA\",\"b\":\"okB\",\"arr\":[\"okX\",\"okY\"],\"nested\":{\"k\":\"okV\"}}");
        // Subset fallback should not overwrite existing baseline
        ServiceData subsetData = ServiceData.builder()
                .relativePath("/orders")
                .contractPath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .originalPayload("{\"a\":\"origA\",\"b\":\"origB\",\"arr\":[\"x\",\"y\"],\"nested\":{\"k\":\"v\"}}")
                .payload("{\"a\":\"subA\"}")
                .mutationTarget(RequestTarget.body("b"))
                .build();
        store.store(subsetData, "{\"a\":\"subA\"}");

        // Apply baseline to a mutated payload with added key, removed key, modified array, and prefix mutation
        ServiceData mutated = ServiceData.builder()
                .relativePath("/orders")
                .contractPath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .originalPayload("{\"a\":\"origA\",\"b\":\"origB\",\"arr\":[\"x\",\"y\"],\"nested\":{\"k\":\"v\"}}")
                .payload("{\"a\":\"  origA\",\"c\":\"extra\",\"arr\":[\"x\",\"mutY\",\"extraZ\"],\"nested\":{\"k\":\"fullReplace\"}}")
                .build();
        String merged = store.apply(mutated, true);
        Assertions.assertThat(merged)
                .contains("\"a\":\"  okA\"", "\"c\":\"extra\"", "\"okX\"", "\"mutY\"", "\"extraZ\"")
                .doesNotContain("\"b\":");

        Assertions.assertThat(store.apply(mutated, false)).isEqualTo(mutated.getPayload());
        store.evictContainingPrimitiveValues(Set.of("nonexistent"));
        Assertions.assertThat(store.apply(mutated, true)).isEqualTo(merged);
        store.evict(baseData);
        Assertions.assertThat(store.apply(mutated, true)).isEqualTo(mutated.getPayload());
        store.store(baseData, "{\"a\":\"restored\"}");
        store.clear();
        Assertions.assertThat(store.apply(baseData, true)).isEqualTo(baseData.getPayload());
    }

    @Test
    void shouldExtractOnlyUsablePathQueryXmlAndScalarIdentifiers() {
        ServiceData baseData = postData("/orders", "{}");
        Assertions.assertThat(ResourceValueExtractor.extractPathValues("", "http://localhost/a")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractPathValues("/a/{b}/c", "://bad-url")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractPathValues("/a/{b}/c", "http://localhost/a")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractIdentifierQueryValues(baseData, "")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractIdentifierQueryValues(baseData, "://bad-url")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractXmlIdentifier(null)).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractXmlIdentifier("plain text")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractXmlIdentifier("<root><name>x</name></root>")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.extractXmlIdentifier("<root><uuid>abc-123</uuid></root>")).contains("abc-123");
        Assertions.assertThat(ResourceValueExtractor.isScalarIdentifierBody("")).isFalse();
        Assertions.assertThat(ResourceValueExtractor.isScalarIdentifierBody("true")).isFalse();
        Assertions.assertThat(ResourceValueExtractor.isScalarIdentifierBody("null")).isFalse();
        Assertions.assertThat(ResourceValueExtractor.isScalarIdentifierBody("has space")).isFalse();
    }

    @Test
    void shouldRecognizeNumericAndBooleanValueShapes() {
        Assertions.assertThat(ValueShape.BOOLEAN)
                .returns(false, ValueShape::isString)
                .returns(false, ValueShape::isNumber)
                .returns(false, ValueShape::isNumericString)
                .returns(false, ValueShape::isNumeric);
        Assertions.assertThat(ValueShape.DECIMAL_NUMBER)
                .returns(true, ValueShape::isNumber).returns(true, ValueShape::isNumeric);
        Assertions.assertThat(ValueShape.DECIMAL_STRING)
                .returns(true, ValueShape::isNumericString).returns(true, ValueShape::isNumeric);
        Assertions.assertThat(ResourceSemanticNaming.valueShape(new BigDecimal("12.34"))).isEqualTo(ValueShape.DECIMAL_NUMBER);
        Assertions.assertThat(ResourceSemanticNaming.valueShape(12.34d)).isEqualTo(ValueShape.DECIMAL_NUMBER);
        Assertions.assertThat(ResourceSemanticNaming.stringShape("12.34")).isEqualTo(ValueShape.DECIMAL_STRING);
        Assertions.assertThat(ResourceSemanticNaming.stringShape("-")).isEqualTo(ValueShape.STRING);
        Assertions.assertThat(ResourceSemanticNaming.stringShape("12..34")).isEqualTo(ValueShape.STRING);
        Assertions.assertThat(ResourceSemanticNaming.sameValue("12.50", "12.5")).isTrue();
        Assertions.assertThat(ResourceSemanticNaming.sameValue("12..5", "12.5")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.valueShape((JsonPrimitive) null)).isEqualTo(ValueShape.STRING);
        Assertions.assertThat(ResourceSemanticNaming.valueShape(new JsonPrimitive(true))).isEqualTo(ValueShape.BOOLEAN);
        Assertions.assertThat(ResourceSemanticNaming.valueShape(true)).isEqualTo(ValueShape.BOOLEAN);
        Assertions.assertThat(ResourceSemanticNaming.stringShape("")).isEqualTo(ValueShape.STRING);
        Assertions.assertThat(ResourceSemanticNaming.stringShape("1".repeat(70))).isEqualTo(ValueShape.STRING);
        Assertions.assertThat(ResourceSemanticNaming.compatibilityQuality("123",
                new TargetField("id", "id", RequestTarget.Location.PATH, ValueShape.INTEGER_NUMBER))).isPositive();
    }

    @Test
    void shouldRecognizeTemporalValuesAndNormalizeResourcePaths() {
        Assertions.assertThat(ResourceSemanticNaming.isTemporalValue("2026-01-01")).isTrue();
        Assertions.assertThat(ResourceSemanticNaming.isTemporalValue("2026-01-01T10:20:30Z")).isTrue();
        Assertions.assertThat(ResourceSemanticNaming.isTemporalValue("2026-01-01X10:20:30")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.lastPathSegment("/orders/42?x=1#top")).isEqualTo("42");
        Assertions.assertThat(ResourceSemanticNaming.lastPathSegment("/orders/42#top")).isEqualTo("42");
        Assertions.assertThat(ResourceSemanticNaming.hasInactiveLifecycleState(null)).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.isIdentifierName(null)).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.isIdentifierName("   ")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.isIdentifierName("---")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.resourceName("/{id}")).isEqualTo("resource");
        Assertions.assertThat(ResourceSemanticNaming.pathSegments(null)).isEmpty();
    }

    @Test
    void shouldDistinguishMetadataAndTraceKeysFromResourceAliases() {
        Assertions.assertThat(ResourceSemanticNaming.isItemMetadataKey("status")).isTrue();
        Assertions.assertThat(ResourceSemanticNaming.isItemMetadataKey("totalStatuses")).isTrue();
        Assertions.assertThat(ResourceSemanticNaming.isItemMetadataKey("customerIdentifier")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.sameParentPath(List.of("a", "b"), List.of("x", "c"))).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.lastRawResourceSegment("/{id}")).isEqualTo("resource");
        Assertions.assertThat(ResourceSemanticNaming.resourceWithTailWordForms("")).isEmpty();
        Assertions.assertThat(ResourceSemanticNaming.resourceIdentifierAliases("/{id}")).isEmpty();
        Assertions.assertThat(ResourceSemanticNaming.precedingPathSegmentAliases("/a/b", "id")).isEmpty();
        Assertions.assertThat(ResourceSemanticNaming.targetAliases("/orders",
                new TargetField("customTag", "customTag", RequestTarget.Location.BODY, ValueShape.STRING))).isNotEmpty();
        Assertions.assertThat(ResourceSemanticNaming.pathAffinity("/orders/items", "/orders/other")).isPositive();
        Assertions.assertThat(ResourceSemanticNaming.isPerRequestTraceKey("")).isFalse();
        Assertions.assertThat(ResourceSemanticNaming.isCorrelatableHeader("X-Customer-Id")).isTrue();
        Assertions.assertThat(ResourceSemanticNaming.compatibilityQuality(ValueShape.INTEGER_NUMBER,
                new TargetField("amount", "amount", RequestTarget.Location.BODY, ValueShape.DECIMAL_NUMBER))).isEqualTo(2);
    }

    @Test
    void shouldPreviewCapturedIdentifiersAndEnrichScalarRequests() {
        enableResourceReuse();
        ServiceData baseData = postData("/orders", "{}");
        Assertions.assertThat(resourcePool.previewEnrichedPayload(baseData, baseData.getPayload())).isEqualTo(baseData.getPayload());
        resourcePool.observe(postData("/customers", "{\"name\":\"A\"}"), request("POST", "/customers", "{\"name\":\"A\"}"),
                response(201, "{\"id\":\"cust-99\"}"));
        Assertions.assertThat(resourcePool.observedResourceCount()).isEqualTo(1L);
        ServiceData orderWithCust = postData("/orders", "{\"customerId\":\"gen\"}");
        Assertions.assertThat(resourcePool.previewEnrichedPayload(orderWithCust, orderWithCust.getPayload()))
                .contains("cust-99");

        ServiceData scalarPost = ServiceData.builder()
                .relativePath("/customers/assign")
                .contractPath("/customers/assign")
                .httpMethod(HttpMethod.POST)
                .contentType("text/plain")
                .payload("\"placeholder\"")
                .build();
        Assertions.assertThat(resourcePool.enrich(scalarPost, "\"placeholder\"").payload()).isEqualTo("cust-99");
    }

    @Test
    void shouldPreserveFullReplacementMutationsWhenApplyingNestedBaseline() {
        SuccessfulBaselineStore store = new SuccessfulBaselineStore();
        ServiceData badOrig = ServiceData.builder().relativePath("/orders").contractPath("/orders")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .originalPayload("{bad").payload("{\"a\":\"1\"}").build();
        Assertions.assertThat(store.apply(badOrig, true)).isEqualTo("{\"a\":\"1\"}");

        store.store(ServiceData.builder().relativePath("/arr").contractPath("/arr").httpMethod(HttpMethod.POST)
                .contentType("application/json").originalPayload("{\"a\":\"same\",\"obj\":{\"x\":1},\"arr\":[1,2]}")
                .payload("{\"a\":\"same\",\"obj\":{\"x\":1},\"arr\":[1,2]}").build(),
                "{\"a\":\"same\",\"obj\":{\"x\":2},\"arr\":[1]}");
        ServiceData arrMutated = ServiceData.builder().relativePath("/arr").contractPath("/arr").httpMethod(HttpMethod.POST)
                .contentType("application/json").originalPayload("{\"a\":\"same\",\"obj\":{\"x\":1},\"arr\":[1,2]}")
                .payload("{\"a\":\"diff\",\"obj\":\"notObj\",\"arr\":[1,2,3],\"nil\":null}").build();
        Assertions.assertThat(store.apply(arrMutated, true)).contains("\"a\":\"diff\"", "\"obj\":\"notObj\"");
    }

    @Test
    void shouldExtractObjectPayloadsWithoutTreatingMetadataAsIdentifiers() {
        Assertions.assertThat(ResourceValueExtractor.responseObjects("not-json", false)).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.requestObjects("not-json")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.requestObjects("123")).isEmpty();
        Assertions.assertThat(ResourceValueExtractor.requestObjects("[{\"a\":1}]")).hasSize(1);
        Assertions.assertThat(ResourceValueExtractor.alignedObjectPayloads("[{\"a\":1}]", "[{\"b\":2}]", 1, 1)).isTrue();
        Assertions.assertThat(ResourceValueExtractor.alignedObjectPayloads("[1]", "[2]", 1, 1)).isFalse();
        Assertions.assertThat(ResourceValueExtractor.valuesAtPath(null, "a")).isEmpty();

        Assertions.assertThat(ResourceValueExtractor.extractXmlIdentifier("<root><id>   </id></root>")).isEmpty();
        Map<String, StoredValue> extractedPrim = new LinkedHashMap<>();
        ResourceValueExtractor.collectPrimitiveValues(
                JsonParser.parseString("{\"_links\":\"skip\",\"id\":\"1\"}").getAsJsonObject(),
                "$.", "response.body.", extractedPrim);
        Assertions.assertThat(extractedPrim).containsKey("$.id");
        ResourceValueExtractor.applyInferredKeyAlias("items", "$.id", extractedPrim);
        Assertions.assertThat(ResourceValueExtractor.responseObjects("{\"a\":\"1\"}", true)).hasSize(1);
        Assertions.assertThat(ResourceValueExtractor.isCollectionResponse("not-json")).isFalse();
    }

    @Test
    void shouldInvalidateCancelledCustomerWithoutAffectingOtherResources() {
        enableResourceReuse();
        ResourceInstance empty = new ResourceInstance(1L, "/items", HttpMethod.POST, null, false, true);
        Assertions.assertThat(empty.hasAnyAlias(Set.of("id"))).isFalse();
        Assertions.assertThat(empty.deleted().active()).isFalse();
        resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), response(201, "{\"id\":\"cust-99\"}"));
        resourcePool.observe(postData("/orders", "{}"), request("POST", "/orders", "{}"), response(201, "{\"id\":\"order-1\"}"));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/customers/{id}")).isTrue();
        Assertions.assertThat(resourcePool.isKnownPoolValue(null)).isFalse();
        Assertions.assertThat(resourcePool.alternativePathParameterValue("", "id", "1")).isEmpty();
        resourcePool.observe(ServiceData.builder().relativePath("/customers/{id}").contractPath("/customers/{id}")
                        .httpMethod(HttpMethod.PUT).contentType("application/json")
                        .payload("{\"status\":\"CANCELLED\"}").originalPayload("{\"status\":\"CANCELLED\"}").build(),
                request("PUT", "/customers/cust-99", "{\"status\":\"CANCELLED\"}"),
                response(200, "{\"id\":\"cust-99\",\"status\":\"CANCELLED\"}"));
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/customers/{id}")).isFalse();
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/orders/{id}")).isTrue();
    }

    @Test
    void shouldInferDistinctRecordKeysInsteadOfMetadataOrDuplicateValues() {
        String arrayWithCandidates = """
                {
                  "widgets": [
                    {"status": "ACTIVE", "dup": "same", "tooLong": "12345678901234567890123456789012345", "hasSpace": "a b", "reference": "REC-101"},
                    {"status": "PENDING", "dup": "same", "tooLong": "abcdef12345678901234567890123456789", "hasSpace": "c d", "reference": "REC-102"}
                  ]
                }
                """;
        Map<String, StoredValue> arrayExtracted = new LinkedHashMap<>();
        ResourceValueExtractor.collectPrimitiveValues(
                JsonParser.parseString(arrayWithCandidates).getAsJsonObject(),
                "$.", "response.body.", arrayExtracted);
        Assertions.assertThat(arrayExtracted).containsKey("$.widgets[].reference");
        StoredValue inferred = arrayExtracted.get("$.widgets[].reference");
        Assertions.assertThat(inferred.value()).isEqualTo("REC-101");
        Assertions.assertThat(inferred.aliases()).contains("widgetid");
        Assertions.assertThat(arrayExtracted.get("$.widgets[].dup").aliases()).doesNotContain("widgetid");
        Assertions.assertThat(arrayExtracted.get("$.widgets[].status").aliases()).doesNotContain("widgetid");
    }

    @Test
    void shouldRecognizeFuzzerMutationsAndReusableTargets() {
        enableResourceReuse();
        ResourceRequestEnricher enricher = (ResourceRequestEnricher) ReflectionTestUtils.getField(resourcePool, "enricher");
        ServiceData modData = ServiceData.builder().relativePath("/orders").httpMethod(HttpMethod.POST)
                .originalPayload("{\"a\":\"1\"}").payload("{\"a\":\"2\"}").build();
        Assertions.assertThat(enricher.wasModifiedByFuzzer(modData, "a", true)).isFalse();
        Assertions.assertThat(enricher.wasModifiedByFuzzer(modData, "a", false)).isTrue();
        ServiceData badJsonMod = ServiceData.builder().relativePath("/orders").httpMethod(HttpMethod.POST)
                .originalPayload("{bad").payload("{\"a\":\"2\"}").build();
        Assertions.assertThat(enricher.wasModifiedByFuzzer(badJsonMod, "a", false)).isFalse();

        Assertions.assertThat(enricher.reusableTargets("{bad", modData, false)).isEmpty();
        Assertions.assertThat(enricher.reusableTargets("123", modData, false)).isEmpty();
        Assertions.assertThat(enricher.reusableTargets(
                "[{\"customerId\":\"1\",\"ids\":[\"a\",\"b\"],\"traceId\":\"t1\",\"nil\":null}]", modData, false)).isNotEmpty();

        ServiceData nonJsonMutated = ServiceData.builder().relativePath("/x").httpMethod(HttpMethod.POST)
                .originalPayload("raw1").payload("raw2").build();
        Assertions.assertThat(ResourceValueExtractor.isRequestBodyFuzzed(nonJsonMutated)).isTrue();
        Assertions.assertThat(ResourceValueExtractor.isFuzzedRequest(nonJsonMutated)).isTrue();
    }

    @Test
    void shouldResolveNestedPathResourcesAndRejectFailedMappings() {
        enableResourceReuse();
        resourcePool.observe(postData("/orgs", "{\"name\":\"O1\"}"), request("POST", "/orgs", "{\"name\":\"O1\"}"),
                response(201, "{\"id\":\"org-1\"}"));
        resourcePool.observe(postData("/orgs/{orgId}/orders", "{\"name\":\"Ord1\"}"),
                request("POST", "/orgs/org-1/orders", "{\"name\":\"Ord1\"}"),
                response(201, "{\"id\":\"ord-100\"}"));
        resourcePool.observe(postData("/orgs/{orgId}/orders", "{\"name\":\"Ord2\"}"),
                request("POST", "/orgs/org-1/orders", "{\"name\":\"Ord2\"}"),
                response(201, "{\"id\":\"ord-200\"}"));

        ServiceData multiVarGet = ServiceData.builder()
                .relativePath("/orgs/{orgId}/orders/{orderId}")
                .contractPath("/orgs/{orgId}/orders/{orderId}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .payload("{\"orgId\":\"gen1\",\"orderId\":\"gen2\",\"extraQuery\":\"q\"}")
                .queryParams(Set.of("extraQuery"))
                .build();
        RuntimeResourcePool.ResolvedRequest multiEnriched = resourcePool.enrich(multiVarGet, multiVarGet.getPayload());
        Assertions.assertThat(multiEnriched.payload()).contains("org-1", "ord-200");
        Assertions.assertThat(resourcePool.alternativePathParameterValue("/orgs/{orgId}/orders/{orderId}", "orderId", "ord-200"))
                .contains("ord-100");
        resourcePool.observe(multiVarGet, request("GET", "/orgs/org-1/orders/ord-200", "{}"),
                response(404, "{\"error\":\"not found\"}"), multiEnriched);
        // A failed source-to-target mapping is no longer offered as an alternative.
        Assertions.assertThat(resourcePool.alternativePathParameterValue("/orgs/{orgId}/orders/{orderId}", "orderId", "ord-200"))
                .isEmpty();
    }

    @Test
    void shouldDiscardSuccessfulPostBaselineAfterConflict() {
        enableResourceReuse();
        ServiceData data = postData("/customers", "{\"name\":\"original\"}");
        resourcePool.observe(data, request("POST", "/customers", "{\"name\":\"accepted\"}"),
                response(201, "{\"id\":\"cust-1\"}"));
        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(data)).isEqualTo("{\"name\":\"accepted\"}");
        resourcePool.observe(data, request("POST", "/customers", "{\"name\":\"accepted\"}"), response(409, "{}"));
        Assertions.assertThat(resourcePool.applySuccessfulRequestBaseline(data)).isEqualTo(data.getPayload());
        Assertions.assertThat(resourcePool.hasLiveResourceFor("/customers/{id}")).isTrue();
    }

    @Test
    void shouldEvictOnlyOldestBaselineWhenCapacityIsExceeded() {
        SuccessfulBaselineStore store = new SuccessfulBaselineStore();
        for (int i = 0; i < 500; i++) {
            store.store(postData("/cap-" + i, "{\"name\":\"original\"}"), "{\"name\":\"saved-" + i + "\"}");
        }
        ServiceData oldest = postData("/cap-0", "{\"name\":\"original\"}");
        Assertions.assertThat(store.apply(oldest, true)).isEqualTo("{\"name\":\"saved-0\"}");
        store.store(postData("/cap-500", "{\"name\":\"original\"}"), "{\"name\":\"newest\"}");
        Assertions.assertThat(store.apply(oldest, true)).isEqualTo(oldest.getPayload());
        Assertions.assertThat(store.apply(postData("/cap-1", oldest.getPayload()), true)).isEqualTo("{\"name\":\"saved-1\"}");
        Assertions.assertThat(store.apply(postData("/cap-500", oldest.getPayload()), true)).isEqualTo("{\"name\":\"newest\"}");
    }

    @Test
    void shouldEvictBaselinesContainingDeletedIdentifiersButKeepUnrelatedValues() {
        SuccessfulBaselineStore store = new SuccessfulBaselineStore();
        ServiceData affected = postData("/orders", "{\"customerId\":\"generated\"}");
        ServiceData unrelated = postData("/notes", "{\"name\":\"generated\"}");
        store.store(affected, "{\"customerId\":\"cust-1\"}");
        store.store(unrelated, "{\"name\":\"cust-1\"}");
        Assertions.assertThat(store.apply(affected, true)).contains("cust-1");
        store.evictContainingPrimitiveValues(Set.of("cust-1"));
        Assertions.assertThat(store.apply(affected, true)).isEqualTo(affected.getPayload());
        Assertions.assertThat(store.apply(unrelated, true)).isEqualTo("{\"name\":\"cust-1\"}");
    }

    @ParameterizedTest
    @CsvSource({"POST,400,cust-1", "POST,500,cust-2", "DELETE,400,cust-1"})
    void shouldPenalizeRejectedCorrelationsButPreserveThemForServerErrors(HttpMethod method, int status, String nextId) {
        enableResourceReuse();
        for (String id : List.of("cust-1", "cust-2")) {
            resourcePool.observe(postData("/customers", "{}"), request("POST", "/customers", "{}"), response(201, "{\"id\":\"" + id + "\"}"));
        }
        String path = method == HttpMethod.DELETE ? "/customers/{customerId}" : "/orders";
        ServiceData data = bodyData(path, method, "{\"customerId\":\"generated\"}", "{\"customerId\":\"generated\"}");
        var resolved = resourcePool.enrich(data, data.getPayload());
        Assertions.assertThat(resolved.payload()).isEqualTo("{\"customerId\":\"cust-2\"}");
        resourcePool.observe(data, request(method.name(), path.replace("{customerId}", "cust-2"), resolved.payload()),
                response(status, "{}"), resolved);
        Assertions.assertThat(resourcePool.enrich(data, data.getPayload()).payload()).isEqualTo("{\"customerId\":\"" + nextId + "\"}");
    }

    @Test
    void shouldKeepPostResourcesWhenPerPathCapRejectsLowerQualityGetObservations() {
        enableResourceReuse();
        for (int i = 0; i < 50; i++) {
            resourcePool.observe(postData("/items", "{}"), request("POST", "/items", "{}"), response(201, "{\"id\":\"post-" + i + "\"}"));
        }
        resourcePool.observe(getData("/items", "{}"), request("GET", "/items", "{}"), response(200, "[{\"id\":\"get-ignored\"}]"));
        Assertions.assertThat(resourcePool.isKnownPoolValue("get-ignored")).isFalse();
        Assertions.assertThat(resourcePool.isKnownPoolValue("post-0")).isTrue();
        resourcePool.observe(postData("/items", "{}"), request("POST", "/items", "{}"), response(201, "{\"id\":\"post-new\"}"));
        Assertions.assertThat(resourcePool.isKnownPoolValue("post-0")).isFalse();
        Assertions.assertThat(resourcePool.isKnownPoolValue("post-1")).isTrue();
        Assertions.assertThat(resourcePool.isKnownPoolValue("post-new")).isTrue();
    }

    @Test
    void shouldEvictOldestResourceAndExchangeAtTheirRespectiveGlobalLimits() {
        enableResourceReuse();
        for (int i = 0; i < 501; i++) {
            String path = "/bulk-" + i;
            resourcePool.observe(postData(path, "{}"), request("POST", path, "{}"), response(201, "{\"id\":\"id-" + i + "\"}"));
        }
        Assertions.assertThat(resourcePool.isKnownPoolValue("id-0")).isFalse();
        Assertions.assertThat(resourcePool.isKnownPoolValue("id-1")).isTrue();
        Assertions.assertThat(resourcePool.isKnownPoolValue("id-500")).isTrue();
        Assertions.assertThat(resourcePool.successfulExchanges("/bulk-244", HttpMethod.POST)).isEmpty();
        Assertions.assertThat(resourcePool.successfulExchanges("/bulk-245", HttpMethod.POST)).hasSize(1);
        Assertions.assertThat(resourcePool.successfulExchanges("/bulk-500", HttpMethod.POST)).hasSize(1);
    }

    @Test
    void shouldNotHarvestEchoedMutatedBodyFieldIntoPoolWhileKeepingServerGeneratedId() {
        enableResourceReuse();
        ServiceData fuzzedPost = ServiceData.builder()
                .relativePath("/routing-rules")
                .contractPath("/routing-rules")
                .originalPayload("{\"pspId\":\"psp-valid\",\"config\":{\"pspId\":\"psp-valid\",\"label\":\"ok\"}}")
                .payload("{\"pspId\":9223372036854775807,\"config\":{\"pspId\":9223372036854775807,\"label\":\"ok\"}}")
                .queryParams(Set.of())
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .mutationTargets(List.of(RequestTarget.body("pspId"), RequestTarget.body("config#pspId")))
                .build();

        resourcePool.observe(
                fuzzedPost,
                request("POST", "/routing-rules", fuzzedPost.getPayload()),
                response(201, "{\"id\":\"rule-1\",\"pspId\":\"9223372036854775807\",\"config\":{\"pspId\":\"9223372036854775807\",\"label\":\"ok\"}}"));

        Assertions.assertThat(resourcePool.isKnownPoolValue("rule-1")).isTrue();
        Assertions.assertThat(resourcePool.isKnownPoolValue("9223372036854775807")).isFalse();

        ServiceData followUpPost = postData("/routing-rules", "{\"pspId\":\"fresh-psp\"}");
        RuntimeResourcePool.ResolvedRequest enriched = resourcePool.enrich(followUpPost, followUpPost.getPayload());
        Assertions.assertThat(enriched.payload()).doesNotContain("9223372036854775807");
    }

    @Test
    void shouldNotOverwriteBooleanWithStringAndShouldCoerceNumericIdIntoStringBodyField() {
        enableResourceReuse();
        ServiceData postOrder = postData("/orders", "{\"attributes\":\"CUSTOM_ATTR\"}");
        resourcePool.observe(
                postOrder,
                request("POST", "/orders", postOrder.getPayload()),
                response(201, "{\"id\":42,\"attributes\":\"CUSTOM_ATTR\"}"));

        ServiceData getOrders = ServiceData.builder()
                .relativePath("/orders").contractPath("/orders")
                .payload("{\"excludeAttributes\":false}")
                .queryParams(Set.of("excludeAttributes"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
        RuntimeResourcePool.ResolvedRequest enrichedGet = resourcePool.enrich(getOrders, getOrders.getPayload());
        Assertions.assertThat(enrichedGet.payload()).isEqualTo("{\"excludeAttributes\":false}");

        ServiceData postChild = postData("/items", "{\"orderId\":\"placeholder\"}");
        RuntimeResourcePool.ResolvedRequest enrichedBody = resourcePool.enrich(postChild, postChild.getPayload());
        Assertions.assertThat(enrichedBody.payload()).isEqualTo("{\"orderId\":\"42\"}");

        ServiceData priorGet = ServiceData.builder()
                .relativePath("/audit").contractPath("/audit")
                .payload("{\"from\":\"2026-01-01T00:00:00Z\",\"a\":91932.77}")
                .queryParams(Set.of("from", "a"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
        resourcePool.observe(priorGet, request("GET", "/audit", priorGet.getPayload()), response(200, "{}"));

        ServiceData intAudit = ServiceData.builder()
                .relativePath("/v1/audit").contractPath("/v1/audit")
                .payload("{\"from\":10,\"a\":5}")
                .queryParams(Set.of("from", "a"))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
        RuntimeResourcePool.ResolvedRequest enrichedInt = resourcePool.enrich(intAudit, intAudit.getPayload());
        Assertions.assertThat(enrichedInt.payload()).isEqualTo("{\"from\":10,\"a\":5}");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"deviceGroupId\":\"CEFAHRMWFEHRJIDUFT\"}|{}|byte|false",
            "{\"deviceGroupId\":\"aGVsbG8=\"}|{}|byte|true",
            "{\"name\":\"x\"}|{\"deviceGroupId\":\"CEFAHRMWFEHRJIDUFT\"}|byte|true",
            "{\"deviceGroupId\":\"CEFAHRMWFEHRJIDUFT\"}|{}|password|true"
    })
    void shouldReuseUnpaddedBase64OnlyWhenTheServerReturnedIt(String sent, String received, String format, boolean reused) {
        enableResourceReuse();
        ServiceData create = postData("/device-groups", sent);
        resourcePool.observe(create, request("POST", "/device-groups", sent), response(201, received));
        ServiceData get = ServiceData.builder().relativePath("/device-groups").contractPath("/device-groups")
                .payload("{\"deviceGroupId\":\"Z2VuZXJhdGVk\"}").queryParams(Set.of("deviceGroupId"))
                .requestPropertyTypes(Map.of("deviceGroupId", new Schema<>().type("string").format(format)))
                .httpMethod(HttpMethod.GET).contentType("application/json").build();

        String enriched = resourcePool.enrich(get, get.getPayload()).payload();

        Assertions.assertThat(enriched.contains("Z2VuZXJhdGVk")).isEqualTo(!reused);
    }

    @Test
    void shouldRespectArrayItemConstraintsUniqueItemsNumericTypesAndJsonRootStrings() {
        enableResourceReuse();
        ServiceData postWorkspace = postData("/workspaces", "{\"SubnetIds\":[\"wsipg-uu6kd6a3\"]}");
        resourcePool.observe(postWorkspace, request("POST", "/workspaces", postWorkspace.getPayload()),
                response(201, "{\"WorkspaceId\":\"wsipg-uu6kd6a3\"}"));

        Schema<?> subnetArraySchema = new Schema<>().type("array").items(
                new Schema<>().type("string").pattern("^(subnet-([0-9a-f]{8}|[0-9a-f]{17}))$").minLength(15));
        ServiceData registerDir = ServiceData.builder()
                .relativePath("/register").contractPath("/register")
                .payload("{\"SubnetIds\":[\"subnet-12345678\",\"subnet-abcdef12\"]}")
                .requestPropertyTypes(Map.of("SubnetIds", subnetArraySchema))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        Assertions.assertThat(resourcePool.enrich(registerDir, registerDir.getPayload()).payload())
                .doesNotContain("wsipg-uu6kd6a3");

        Schema<?> uniqueArraySchema = new Schema<>().type("array").uniqueItems(true)
                .items(new Schema<>().type("string"));
        ServiceData postLib = postData("/libraries", "{\"libraryId\":\"lib-1\"}");
        resourcePool.observe(postLib, request("POST", "/libraries", postLib.getPayload()),
                response(201, "{\"id\":\"lib-1\"}"));
        ServiceData createUser = ServiceData.builder()
                .relativePath("/users").contractPath("/users")
                .payload("{\"libraryIds\":[\"a\",\"b\"]}")
                .requestPropertyTypes(Map.of("libraryIds", uniqueArraySchema))
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
        Assertions.assertThat(resourcePool.enrich(createUser, createUser.getPayload()).payload())
                .isEqualTo("{\"libraryIds\":[\"a\",\"b\"]}");

        ServiceData getPet = ServiceData.builder()
                .relativePath("/pet/{petId}").contractPath("/pet/{petId}")
                .payload("{\"petId\":\"14\"}")
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
        resourcePool.observe(getPet, request("GET", "/pet/14", ""), response(200, "{}"));
        ServiceData postOrder = postData("/store/order", "{\"petId\":10}");
        Assertions.assertThat(resourcePool.enrich(postOrder, postOrder.getPayload()).payload())
                .isEqualTo("{\"petId\":14}");

        ServiceData postPatient = postData("/hospitals/{hospitalId}/patients", "{\"name\":\"Bob\"}");
        resourcePool.observe(postPatient, request("POST", "/hospitals/h1/patients", postPatient.getPayload()),
                response(201, "{\"id\":\"pat-77\"}"));
        ServiceData jsonScalarCheckout = ServiceData.builder()
                .relativePath("/hospitals/{hospitalId}/patients/checkout")
                .contractPath("/hospitals/{hospitalId}/patients/checkout")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .payload("\"placeholder\"").build();
        Assertions.assertThat(resourcePool.enrich(jsonScalarCheckout, "\"placeholder\"").payload())
                .isEqualTo("\"pat-77\"");

        ServiceData getStrArg = ServiceData.builder()
                .relativePath("/calc/{op}/{arg1}/{arg2}").contractPath("/calc/{op}/{arg1}/{arg2}")
                .payload("{\"op\":\"add\",\"arg1\":\"NOT_A_NUMBER\",\"arg2\":\"x\"}")
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
        resourcePool.observe(getStrArg, request("GET", "/calc/add/NOT_A_NUMBER/x", ""), response(200, "{}"));
        ServiceData getNumArg = ServiceData.builder()
                .relativePath("/calc/{op}/{arg1}/{arg2}").contractPath("/calc/{op}/{arg1}/{arg2}")
                .payload("{\"op\":\"add\",\"arg1\":12.5,\"arg2\":3.5}")
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
        Assertions.assertThat(resourcePool.enrich(getNumArg, getNumArg.getPayload()).payload())
                .contains("\"arg1\":12.5");

        ServiceData postIdent = postData("/api/journalpost/for-bruker", "{\"ident\":\"e)h##15G<=2\"}");
        resourcePool.observe(postIdent, request("POST", "/api/journalpost/for-bruker", postIdent.getPayload()),
                response(200, "{}"));
        ServiceData deleteMottaker = ServiceData.builder()
                .relativePath("/api/brevmottaker/{behandlingId}/{mottakerId}")
                .contractPath("/api/brevmottaker/{behandlingId}/{mottakerId}")
                .payload("{\"behandlingId\":9,\"mottakerId\":8}")
                .httpMethod(HttpMethod.DELETE).contentType("application/json").build();
        Assertions.assertThat(resourcePool.resolvePathParameters(deleteMottaker))
                .doesNotContainEntry("mottakerId", "e)h##15G<=2");

        ServiceData formatChecked = ServiceData.builder()
                .relativePath("/messages").contractPath("/messages")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .requestPropertyTypes(Map.of(
                        "From", new Schema<>().type("string").format("email"),
                        "resumeToken", new Schema<>().type("string").format("byte"),
                        "origin", new Schema<>().type("string").format("uri")))
                .build();
        Assertions.assertThat(formatChecked.isAllowedFieldValue("From", "2026-01-01T00:00:00Z")).isFalse();
        Assertions.assertThat(formatChecked.isAllowedFieldValue("From", "alice@example.com")).isTrue();
        Assertions.assertThat(formatChecked.isAllowedFieldValue("resumeToken", "not base64!")).isFalse();
        Assertions.assertThat(formatChecked.isAllowedFieldValue("resumeToken", "aGVsbG8=")).isTrue();
        Assertions.assertThat(formatChecked.isAllowedFieldValue("origin", "GVI")).isFalse();
        Assertions.assertThat(formatChecked.isAllowedFieldValue("origin", "https://example.com")).isTrue();

        FuzzingData sameNameParamAndBody = FuzzingData.builder()
                .method(HttpMethod.POST).path("/items/{type}").contractPath("/items/{type}")
                .payload("{\"type\":\"bodyVal\"}")
                .requestContentTypes(List.of("application/json"))
                .requestPropertyTypes(Map.of("type", new Schema<>().type("string")))
                .parameterPropertyTypes(Map.of("type", new Schema<>().type("string")._enum(List.of("ONLY_PATH"))))
                .build();
        ServiceData sd = ServiceData.from(sameNameParamAndBody).build();
        Assertions.assertThat(sd.isDiscriminatorOrConstantField("type", "type")).isFalse();
        Assertions.assertThat(sd.isAllowedFieldValue("type", RequestTarget.Location.PATH, "OTHER")).isFalse();
        Assertions.assertThat(sd.isAllowedFieldValue("type", RequestTarget.Location.PATH, "ONLY_PATH")).isTrue();

        CatsHeader uuidHeader = CatsHeader.builder().name("ClientUndoRedoActionGroupId")
                .value("11111111-1111-1111-1111-111111111111").format("uuid").build();
        ServiceData headerData = ServiceData.builder()
                .relativePath("/api/actions").contractPath("/api/actions")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .headers(Set.of(uuidHeader)).build();
        var enrichedHeaders = resourcePool.enrichHeaders(headerData,
                List.of(new KeyValuePair<>("ClientUndoRedoActionGroupId", uuidHeader.getValue())));
        Assertions.assertThat(enrichedHeaders.headers().getFirst().getValue())
                .isEqualTo("11111111-1111-1111-1111-111111111111");
    }

    @Test
    void shouldNotLetNestedRequestBodyIdOverridePathParameterOnEmptyResponsePut() {
        enableResourceReuse();
        ServiceData getOrg = getData("/organizations/{orgId}", "{\"orgId\":\"DEFAULT\"}");
        resourcePool.observe(getOrg,
                request("GET", "/management/organizations/DEFAULT", "{\"orgId\":\"DEFAULT\"}"),
                response(200, "{\"id\":\"DEFAULT\",\"name\":\"Default organization\",\"flows\":[]}"),
                null);

        String putBody = "{\"name\":\"Updated\",\"flows\":[{\"id\":\"FLOW_CHILD_ID_123\",\"enabled\":false}]}";
        ServiceData putOrg = ServiceData.builder()
                .relativePath("/organizations/{orgId}")
                .contractPath("/organizations/{orgId}")
                .httpMethod(HttpMethod.PUT)
                .payload(putBody)
                .pathParamsPayload("{\"orgId\":\"DEFAULT\"}")
                .queryParams(Set.of())
                .contentType("application/json")
                .build();
        resourcePool.observe(putOrg,
                request("PUT", "/management/organizations/DEFAULT", putBody),
                response(204, ""),
                null);

        ServiceData auditGet = getData("/organizations/{orgId}/audit", "{\"orgId\":\"DEFAULT\"}");
        var enriched = resourcePool.enrich(auditGet, "{\"orgId\":\"DEFAULT\"}");
        Assertions.assertThat(enriched.payload()).contains("\"orgId\":\"DEFAULT\"")
                .doesNotContain("FLOW_CHILD_ID_123");
    }

    @Test
    void shouldTrackWildcardAcceptFallbackPerServerNormalizeTrailingSlashAndResetOnClear() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", false);
        ServiceData getReport = getData("/reports/{type}", "{}");
        ServiceData postReport = postData("/reports/{type}", "{}");

        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://localhost:8080", getReport)).isFalse();

        resourcePool.recordWildcardAcceptFallback("http://localhost:8080/", getReport);

        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://localhost:8080", getReport)).isTrue();
        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://localhost:8080/", getReport)).isTrue();
        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://other:8080", getReport)).isFalse();
        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://localhost:8080", postReport)).isFalse();

        resourcePool.recordWildcardAcceptFallback("http://localhost:8080", null);
        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://localhost:8080", null)).isFalse();
        ServiceData blankPath = ServiceData.builder().relativePath(" ").contractPath("").httpMethod(HttpMethod.GET).build();
        resourcePool.recordWildcardAcceptFallback("http://localhost:8080", blankPath);
        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://localhost:8080", blankPath)).isFalse();

        resourcePool.clear();
        Assertions.assertThat(resourcePool.usesWildcardAcceptFallback("http://localhost:8080", getReport)).isFalse();
    }

    @Test
    void shouldNotInjectNonNumericResponseStringIntoNumericBodyFieldOrTypedPathParam() {
        enableResourceReuse();
        ServiceData getNotificationTypes = getData("/notifications/types", "{}");
        resourcePool.observe(getNotificationTypes, request("GET", "/notifications/types", ""),
                response(200, "[{\"type\":\"media\"}]"));

        Schema<?> int64Schema = new Schema<>().type("integer").format("int64");
        ServiceData deletePermission = ServiceData.builder()
                .relativePath("/permissions")
                .contractPath("/permissions")
                .httpMethod(HttpMethod.DELETE)
                .sendsRequestBody(true)
                .contentType("application/json")
                .payload("{\"notificationId\":5,\"userId\":1}")
                .requestPropertyTypes(Map.of("notificationId", int64Schema, "userId", int64Schema))
                .build();
        Assertions.assertThat(resourcePool.enrich(deletePermission, deletePermission.getPayload()).payload())
                .contains("\"notificationId\":5")
                .doesNotContain("media");

        ServiceData deleteBulkUntyped = ServiceData.builder()
                .relativePath("/permissions/bulk")
                .contractPath("/permissions/bulk")
                .httpMethod(HttpMethod.DELETE)
                .sendsRequestBody(true)
                .contentType("application/json")
                .payload("[{\"notificationId\":5,\"userId\":1}]")
                .build();
        Assertions.assertThat(resourcePool.enrich(deleteBulkUntyped, deleteBulkUntyped.getPayload()).payload())
                .contains("\"notificationId\":5")
                .doesNotContain("media");

        ServiceData postWidget = postData("/widgets", "{\"name\":\"w\"}");
        resourcePool.observe(postWidget, request("POST", "/widgets", postWidget.getPayload()),
                response(201, "{\"id\":\"507f1f77bcf86cd799439011\"}"));
        ServiceData getUntypedWidget = getData("/widgets/{id}", "{\"id\":1}");
        Assertions.assertThat(resourcePool.enrich(getUntypedWidget, getUntypedWidget.getPayload()).payload())
                .contains("507f1f77bcf86cd799439011");

        ServiceData getTypedWidget = ServiceData.builder()
                .relativePath("/widgets/{id}")
                .contractPath("/widgets/{id}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .payload("{\"id\":1}")
                .parameterPropertyTypes(Map.of("id", int64Schema))
                .build();
        Assertions.assertThat(resourcePool.enrich(getTypedWidget, getTypedWidget.getPayload()).payload())
                .contains("\"id\":1")
                .doesNotContain("507f1f77bcf86cd799439011");
    }

    @ParameterizedTest
    @CsvSource({"44,true", "45,false", "89,false"})
    void shouldOnlyReplaceGeneratedMapEntryWhenPooledValueSatisfiesMapValueSchema(int pooledLength, boolean replaced) {
        enableResourceReuse();
        String pooledKey = "K".repeat(pooledLength);
        resourcePool.observe(postData("/applications/{applicationId}/batch-job", "{}"),
                request("POST", "/applications/app-1/batch-job", "{}"),
                response(201, "{\"key\":\"" + pooledKey + "\"}"));
        Schema<?> jobParams = new Schema<>().type("object")
                .additionalProperties(new Schema<>().type("string").maxLength(44));
        String generated = "{\"jobParams\":{\"key\":\"GENERATED\"}}";
        ServiceData startJob = ServiceData.builder()
                .relativePath("/applications/{applicationId}/batch-job")
                .contractPath("/applications/{applicationId}/batch-job")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .payload(generated)
                .originalPayload(generated)
                .requestPropertyTypes(Map.of("jobParams", jobParams))
                .build();

        RuntimeResourcePool.ResolvedRequest resolved = resourcePool.enrich(startJob, startJob.getPayload());

        Assertions.assertThat(resolved.payload()).contains(replaced ? "\"key\":\"" + pooledKey + "\"" : "\"key\":\"GENERATED\"");
    }

    @Test
    void shouldNotDoubleWrapArrayPathParamsOrParseJsonTextIntoStringFields() {
        enableResourceReuse();
        ServiceData firstRoad = getData("/Road/{ids}", "{\"ids\":[\"A\",\"B\"]}");
        resourcePool.observe(firstRoad,
                request("GET", "/Road/%5B%22A%22%2C%22B%22%5D", "{\"ids\":[\"A\",\"B\"]}"),
                response(200, "{}"));
        ServiceData secondRoad = getData("/Road/{ids}", "{\"ids\":[\"C\",\"D\"]}");
        String enrichedRoad = resourcePool.enrich(secondRoad, secondRoad.getPayload()).payload();
        Assertions.assertThat(enrichedRoad).doesNotContain("[[");

        ServiceData firstProps = postData("/transitions/{transitionId}/properties", "{\"value\":\"{\\\"size\\\":\\\"medium\\\"}\"}");
        resourcePool.observe(firstProps,
                request("POST", "/transitions/1/properties", firstProps.getPayload()),
                response(200, "{\"value\":\"{\\\"size\\\":\\\"medium\\\"}\"}"));
        ServiceData secondProps = postData("/transitions/{transitionId}/properties", "{\"value\":\"initial\"}");
        String enrichedProps = resourcePool.enrich(secondProps, secondProps.getPayload()).payload();
        Assertions.assertThat(JsonUtils.parseAsJsonElement(enrichedProps).getAsJsonObject().get("value").isJsonPrimitive()).isTrue();
    }

    @Test
    void shouldNotInjectUnpaddedRequestTextViaChildPathFallbackIntoByteParameter() {
        enableResourceReuse();
        ServiceData priorChild = getData("/users/{userId}/devices/{deviceId}",
                "{\"userId\":\"aGVsbG8=\",\"deviceId\":\"NCKUFFNDOKETHCWLMAWRPGT\"}");
        resourcePool.observe(priorChild,
                request("GET", "/users/aGVsbG8=/devices/NCKUFFNDOKETHCWLMAWRPGT", priorChild.getPayload()),
                response(200, "{}"));

        Schema<?> byteSchema = new Schema<>().type("string").format("byte");
        ServiceData verifyEndpoint = ServiceData.builder()
                .relativePath("/users/{userId}/pushendpoints/{pushEndpointId}/verify")
                .contractPath("/users/{userId}/pushendpoints/{pushEndpointId}/verify")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .payload("{\"message\":\"hi\"}")
                .pathParamsPayload("{\"userId\":\"aGVsbG8=\",\"pushEndpointId\":\"d29ybGQ=\"}")
                .parameterPropertyTypes(Map.of("userId", byteSchema, "pushEndpointId", byteSchema))
                .build();

        String enrichedPath = resourcePool.enrich(verifyEndpoint, verifyEndpoint.getPayload()).pathParamsPayload();
        Assertions.assertThat(enrichedPath).contains("\"pushEndpointId\":\"d29ybGQ=\"")
                .doesNotContain("NCKUFFNDOKETHCWLMAWRPGT");
    }

    @Test
    void shouldEnrichCollidingPathAndQueryParametersIndependentlyWithoutTypeCrossContamination() {
        enableResourceReuse();
        ServiceData created = postData("/tokens", "{\"name\":\"demo\"}");
        resourcePool.observe(created, request("POST", "/tokens", created.getPayload()),
                response(201, "{\"token\":\"tok-live-99\"}"));

        Schema<?> stringSchema = new Schema<>().type("string");
        Schema<?> integerSchema = new Schema<>().type("integer");
        Schema<?> arraySchema = new Schema<>().type("array").items(new Schema<>().type("string"));
        ServiceData incompatibleIntGet = ServiceData.builder()
                .relativePath("/tokens/{token}")
                .contractPath("/tokens/{token}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .payload("{\"token\":\"orig-path\",\"__cats_query_token\":42}")
                .queryParams(Set.of("token"))
                .queryParamAliases(Map.of("__cats_query_token", "token"))
                .requestPropertyTypes(Map.of("token", stringSchema, "__cats_query_token", integerSchema))
                .build();

        JsonObject enrichedIncompatibleInt = JsonUtils.parseAsJsonElement(
                resourcePool.enrich(incompatibleIntGet, incompatibleIntGet.getPayload()).payload()).getAsJsonObject();
        Assertions.assertThat(enrichedIncompatibleInt.get("token").getAsString()).isEqualTo("tok-live-99");
        Assertions.assertThat(enrichedIncompatibleInt.get("__cats_query_token").getAsJsonPrimitive().isNumber()).isTrue();
        Assertions.assertThat(enrichedIncompatibleInt.get("__cats_query_token").getAsInt()).isEqualTo(42);

        ServiceData arrayQueryGet = ServiceData.builder()
                .relativePath("/tokens/{token}")
                .contractPath("/tokens/{token}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .payload("{\"token\":\"orig-path\",\"__cats_query_token\":[\"orig-q\"]}")
                .queryParams(Set.of("token"))
                .queryParamAliases(Map.of("__cats_query_token", "token"))
                .requestPropertyTypes(Map.of("token", stringSchema, "__cats_query_token", arraySchema))
                .build();

        JsonObject enrichedArrayQuery = JsonUtils.parseAsJsonElement(
                resourcePool.enrich(arrayQueryGet, arrayQueryGet.getPayload()).payload()).getAsJsonObject();
        Assertions.assertThat(enrichedArrayQuery.get("token").getAsString()).isEqualTo("tok-live-99");
        Assertions.assertThat(enrichedArrayQuery.get("__cats_query_token").isJsonArray()).isTrue();

        ServiceData queryFuzzedGet = ServiceData.builder()
                .relativePath("/tokens/{token}")
                .contractPath("/tokens/{token}")
                .httpMethod(HttpMethod.GET)
                .contentType("application/json")
                .payload("{\"token\":\"orig-path\",\"__cats_query_token\":\"FUZZED_QUERY\"}")
                .originalPayload("{\"token\":\"orig-path\",\"__cats_query_token\":\"orig-q\"}")
                .queryParams(Set.of("token"))
                .queryParamAliases(Map.of("__cats_query_token", "token"))
                .requestPropertyTypes(Map.of("token", stringSchema, "__cats_query_token", stringSchema))
                .mutationTargets(Set.of(RequestTarget.query("token")))
                .build();

        JsonObject enrichedFuzzed = JsonUtils.parseAsJsonElement(
                resourcePool.enrich(queryFuzzedGet, queryFuzzedGet.getPayload()).payload()).getAsJsonObject();
        Assertions.assertThat(enrichedFuzzed.get("token").getAsString()).isEqualTo("tok-live-99");
        Assertions.assertThat(enrichedFuzzed.get("__cats_query_token").getAsString()).isEqualTo("FUZZED_QUERY");
    }

    private void enableResourceReuse() {
        ReflectionTestUtils.setField(processingArguments, "reuseSuccessfulResources", true);
    }

    private ServiceData bodyData(String path, HttpMethod method, String originalPayload, String payload) {
        return ServiceData.builder().relativePath(path).contractPath(path).payload(payload).originalPayload(originalPayload)
                .queryParams(Set.of()).httpMethod(method).contentType("application/json").build();
    }

    private ServiceData postData(String path, String payload) {
        return ServiceData.builder().relativePath(path).contractPath(path).payload(payload).queryParams(Set.of())
                .httpMethod(HttpMethod.POST).contentType("application/json").build();
    }

    @Test
    void shouldNotStoreDegenerateEmptyBaselineWhenOriginalPayloadIsNonEmpty() {
        SuccessfulBaselineStore store = new SuccessfulBaselineStore();
        String richOriginal = "{\"customerId\":\"cust-1\",\"couponId\":\"cpn-1\"}";
        ServiceData requiredOnly = ServiceData.builder()
                .relativePath("/coupons-redemptions").contractPath("/coupons-redemptions")
                .payload("{}").originalPayload(richOriginal)
                .queryParams(Set.of()).httpMethod(HttpMethod.POST).contentType("application/json")
                .mutationTargets(List.of(RequestTarget.requestBody())).build();

        store.store(requiredOnly, "{}");

        ServiceData happyPathReplay = ServiceData.builder()
                .relativePath("/coupons-redemptions").contractPath("/coupons-redemptions")
                .payload(richOriginal).originalPayload(richOriginal)
                .queryParams(Set.of()).httpMethod(HttpMethod.POST).contentType("application/json").build();
        Assertions.assertThat(store.apply(happyPathReplay, true)).isEqualTo(richOriginal);
    }

    private ServiceData getData(String path, String payload) {
        return ServiceData.builder().relativePath(path).contractPath(path).payload(payload).queryParams(Set.of())
                .httpMethod(HttpMethod.GET).contentType("application/json").build();
    }

    private CatsRequest request(String method, String path, String payload) {
        return CatsRequest.builder().httpMethod(method).url("http://localhost" + path).payload(payload).build();
    }

    private CatsResponse response(int code, String body) {
        return CatsResponse.from(code, body, "", 0);
    }

    @ParameterizedTest
    @CsvSource({"/division/{divisionId}.{format},4.json,divisionId,4", "/division/{divisionId}.{format},4.json,format,json", "/range/{from}-{to},a-b,to,b", "/pets/{petId},7.json,petId,7.json", "/pets/{petId},7%0A,petId,7", "/pets/{petId}?key={key},7?key=k,petId,7", "/pets/{petId}#update,7,petId,7"})
    void shouldReadEachParameterOfAPathSegment(String template, String segment, String parameter, String expected) {
        String url = "http://localhost/v1" + template.substring(0, template.lastIndexOf('/') + 1) + segment;

        Map<String, StoredValue> values = ResourceValueExtractor.extractPathValues(template, url);

        Assertions.assertThat(values.keySet()).allSatisfy(name -> Assertions.assertThat(name).doesNotContain("{", "}"));
        Assertions.assertThat(values.get(parameter)).satisfies(value -> {
            Assertions.assertThat(String.valueOf(value.value()).strip()).isEqualTo(expected);
            Assertions.assertThat(value.sourceLocation()).isEqualTo("request.path." + parameter);
        });
        Assertions.assertThat(values).allSatisfy((name, value) -> Assertions.assertThat(value.aliases().contains("division")).isEqualTo("divisionId".equals(name)));
    }
}
