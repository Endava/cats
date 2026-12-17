package com.endava.cats.report.error.extract;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

@QuarkusTest
class ErrorBodyExtractionTest {

    @ParameterizedTest
    @ValueSource(strings = {"error", "fault", "failure"})
    void shouldKeepCompleteValidationItemsWithTheirOwnEnvelopeMetadata(String envelope) {
        String cut = """
                {"%s":{"code":"E42","errors":[{"location":"order","message":"invalid"}],
                  "trace":"at shop.Order.load(Order.java:23)","message":"truncated""".formatted(envelope);
        ErrorCause cause = ErrorBodyExtraction.extract(cut);
        Assertions.assertThat(cause.errorType()).isEqualTo("E42");
        Assertions.assertThat(cause.messages()).containsExactly("order: invalid");
        Assertions.assertThat(cause.stackFrame()).isEqualTo("shop.Order.load@Order.java:23");
    }

    @Test
    void shouldUnwrapTruncatedEnvelopeAppearingAfterLeadingWrapperFields() {
        String cut = """
                {"success":false,"status":422,"code":"OUTER","error":{"code":"E42",
                  "errors":[{"loc":["body","id"],"msg":"invalid character: found `H` at 0","input":"HXYZ"},{"loc":["body","name"],"msg":"cut""";
        ErrorCause cause = ErrorBodyExtraction.extract(cut);
        Assertions.assertThat(cause.errorType()).isEqualTo("E42");
        Assertions.assertThat(cause.messages()).containsExactly("body.id: invalid character: found `<INPUT>` at 0");
    }

    @Test
    void shouldUseTheDeepestSoapSubcodeWithoutTakingCodesFromDetail() {
        String body = """
                <s:Fault xmlns:s="http://www.w3.org/2003/05/soap-envelope" xmlns:m="urn:shop">
                  <s:Code><s:Value>s:Sender</s:Value>
                    <s:Subcode><s:Value>m:Order</s:Value>
                      <s:Subcode><s:Value>m:Denied</s:Value></s:Subcode>
                    </s:Subcode>
                  </s:Code>
                  <s:Detail><m:Code><m:Value>unrelated</m:Value></m:Code><message>Order refused</message></s:Detail>
                </s:Fault>""";
        ErrorCause cause = ErrorBodyExtraction.extract(body);
        Assertions.assertThat(cause.errorType()).isEqualTo("Denied");
        Assertions.assertThat(cause.type().problemType()).isEqualTo("urn:shop");
        Assertions.assertThat(cause.messages()).containsExactly("Order refused");
    }

    @Test
    void shouldReadSoapElevenAndPreserveMixedContent() {
        String body = """
                <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
                  <s:Body><s:Fault><faultcode>s:Client</faultcode>
                  <faultstring>Cannot <b>create</b> order &amp; <![CDATA[charge]]></faultstring>
                  </s:Fault></s:Body>
                </s:Envelope>""";
        ErrorCause cause = ErrorBodyExtraction.extract(body);
        Assertions.assertThat(cause.errorType()).isEqualTo("Client");
        Assertions.assertThat(cause.messages()).containsExactly("Cannot create order & charge");
    }

    @ParameterizedTest
    @ValueSource(strings = {"about:blank", "https://api.test/orders/42", "https://api.test/problem?id=1", "urn:bad uri"})
    void shouldApplyTheSameVolatileTypeExclusionsToXmlProblems(String type) {
        String problem = "<problem><type>%s</type><instance>https://api.test/orders/42</instance><title>Invalid</title></problem>";
        Assertions.assertThat(ErrorBodyExtraction.extract(problem.formatted(type)).type().problemType()).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", "\\n", "\\t"})
    void shouldReturnNoStructuredCauseForATruncatedBodyWithOnlyABlankTrace(String trace) {
        String body = "{\"trace\":\"" + trace;

        Assertions.assertThat(new StructuredJsonErrorExtractor().extract(body)).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"<br>", "<BR />", "<br\n/>", "<hr>", "<HR class='x'>",
            "</p>", "</div>", "</h1>", "</H6>", "</li>", "</tr>", "</pre>", "</title>", "</table>", "</ul>", "</ol>"})
    void shouldKeepHtmlLineBreaksBetweenMessageFragments(String separator) {
        String body = "<html><title>Error</title><body>first" + separator + "second</body></html>";

        Assertions.assertThat(ErrorBodyExtraction.extract(body))
                .isEqualTo(new ErrorCause("Error", List.of("first second"), ""));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"message\":\"bad\",\"cut\":", "{\"detail\":\" \",\"reason\":\"bad\",\"cut\":",
            "{\"description\":\"bad\",\"cut\":"})
    void shouldRecoverTruncatedMessagesWhenEarlierDetailKeysAreAbsentOrBlank(String body) {
        Assertions.assertThat(ErrorBodyExtraction.extract(body).detail(ErrorBodyExtraction.MAX_SUMMARY_MESSAGES)).isEqualTo("bad");
    }

    @Test
    void shouldExtractTomcatPagesCutInsideTheirCssByTheirTitle() {
        String cut = "<!doctype html><html lang=\"en\"><head><title>HTTP Status 400 – Bad Request</title><style type=\"text/css\">h1 {font-family:Tahoma";

        Assertions.assertThat(ErrorBodyExtraction.extract(cut)).isEqualTo(new ErrorCause("HTTP Status 400 – Bad Request", List.of(), ""));
    }

    @Test
    void shouldNotTreatAnAbsoluteUrlAsAFieldLocation() {
        String body = """
                {"errors":[{"location":"https://host.test/items?ref=private","message":"rejected"}]}
                """;
        Assertions.assertThat(ErrorBodyExtraction.extract(body).messages()).containsExactly("rejected");
    }

    @Test
    void shouldReadSimpleXmlEnvelopesAndDecodeText() {
        String body = "<error xmlns:x='urn:test'><code>E-12</code><x:message>a &amp; b</x:message><detail>c</detail></error>";
        ErrorCause cause = ErrorBodyExtraction.extract(body);
        Assertions.assertThat(cause.errorType()).isEqualTo("E-12");
        Assertions.assertThat(cause.messages()).containsExactly("a & b", "c");

        String soap12 = "<env:Envelope xmlns:env='http://www.w3.org/2003/05/soap-envelope'><env:Body><env:Fault>"
                + "<env:Code><env:Value>env:Sender</env:Value></env:Code>"
                + "<env:Reason><env:Text xml:lang='en'>Invalid order</env:Text></env:Reason>"
                + "</env:Fault></env:Body></env:Envelope>";
        ErrorCause soapCause = ErrorBodyExtraction.extract(soap12);
        Assertions.assertThat(soapCause.errorType()).isEqualTo("Sender");
        Assertions.assertThat(soapCause.messages()).containsExactly("Invalid order");

        String problemXml = "<problem xmlns='urn:ietf:rfc:7807'><title>Out of Credit</title><detail>Balance is 30.</detail></problem>";
        ErrorCause problemCause = ErrorBodyExtraction.extract(problemXml);
        Assertions.assertThat(problemCause.errorType()).isEqualTo("Out of Credit");
        Assertions.assertThat(problemCause.messages()).containsExactly("Balance is 30.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"<error><message>broken", "<other>unknown</other>",
            "<!DOCTYPE error [<!ENTITY x 'expanded'>]><error><message>&x;</message></error>"})
    void shouldFallBackToTextOnInvalidOrUnsupportedXml(String body) {
        Assertions.assertThat(ErrorBodyExtraction.extract(body).messages()).containsExactly(body);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{\"errors\":{\"address\":{\"city\":[\"required\"]},\"name\":[\"too long\",\"blank\"]}} | address.city: required; name: too long; name: blank",
            "{\"detail\":[{\"loc\":[\"body\",\"age\"],\"msg\":\"Field required\"}]} | body.age: Field required",
            "{\"errors\":[{\"pointer\":\"#/profile/color\",\"detail\":\"bad\"}]} | profile.color: bad",
            "{\"errors\":[{\"code\":\"invalid\",\"detail\":\"must be valid\",\"source\":{\"pointer\":\"/data/attributes/email\"}}]} | data.attributes.email: code='invalid': must be valid",
            "{\"errors\":[{\"detail\":\"unsupported filter\",\"source\":{\"parameter\":\"filter\"}}]} | filter: unsupported filter",
            "{\"errors\":[{\"message\":\"Invalid input\",\"path\":[\"createOrder\",\"id\"],\"extensions\":{\"code\":\"BAD_USER_INPUT\"}}]} | createOrder.id: code='BAD_USER_INPUT': Invalid input",
            "{\"errors\":[{\"message\":\"Not authorized\",\"extensions\":{\"code\":\"UNAUTHENTICATED\"}}]} | UNAUTHENTICATED: Not authorized",
            "[\"first\",\"second\"] | first; second"
    })
    void shouldRenderStructuredMessagesWithTheirLocation(String body, String detail) {
        Assertions.assertThat(ErrorBodyExtraction.extract(body).detail(ErrorBodyExtraction.MAX_SUMMARY_MESSAGES)).isEqualTo(detail);
    }

    @Test
    void shouldAnalyzeTheContentOfJsonStringBodies() {
        ErrorCause cause = ErrorBodyExtraction.extract("\"Cannot destructure property 'title' of 'article' as it is undefined.\"");

        Assertions.assertThat(cause).isEqualTo(new ErrorCause("", List.of("Cannot destructure property 'title' of 'article' as it is undefined."), ""));
        Assertions.assertThat(ErrorBodyExtraction.extract("\"\\nInvalid call in\\n/app/x.js:1:2\\n  104  AND: x").messages())
                .containsExactly("Invalid call in\n/app/x.js:1:2\n  104  AND: x");
        Assertions.assertThat(ErrorBodyExtraction.extract("\"a\" and \"b\"").messages()).containsExactly("\"a\" and \"b\"");
    }

    @Test
    void shouldDescribeObjectsWithoutErrorFieldsByTheirLeaves() {
        Assertions.assertThat(ErrorBodyExtraction.extract("{ \"msg\" : \"Bad credentials\", \"status\" : \"BAD_REQUEST\" }").messages())
                .containsExactly("Bad credentials");
        Assertions.assertThat(ErrorBodyExtraction.extract("{\"user\":{\"name\":\"bob\",\"tags\":[\"a\"],\"age\":null}}").messages())
                .containsExactly("user.name: bob; user.tags[]: a; user.age: null");
        Assertions.assertThat(ErrorBodyExtraction.extract("{}").messages()).containsExactly("{}");
    }

    @Test
    void shouldIgnoreNumericTimingOnlyAlongsideTheErrorAndRetainNestedTimeFields() {
        var cause = ErrorBodyExtraction.extract("""
                {"status":{"error":"invalid","time":"after closing"},"time":1.2e-6,"took":12,"processingTimeMs":4}""");
        Assertions.assertThat(cause.messages()).containsExactly("status.error: invalid; status.time: after closing");
        Assertions.assertThat(ErrorBodyExtraction.extract("{\"time\":42}").messages()).containsExactly("time: 42");
    }

    @Test
    void shouldSplitRubyExceptionInspections() {
        ErrorCause cause = ErrorBodyExtraction.extract("{\"status\":500,\"error\":\"Internal Server Error\",\"exception\":\"#<NoMethodError: undefined method 'x' for nil>\"}");

        Assertions.assertThat(cause).isEqualTo(new ErrorCause("NoMethodError", List.of("undefined method 'x' for nil"), ""));
    }

    @Test
    void shouldAnalyzeTheHeadAndTailOfVeryLongBodies() {
        String traceback = "Traceback (most recent call last):\n" + "  File \"/usr/lib/python3.12/site-packages/x.py\", line 1, in f\n".repeat(2000)
                + "  File \"/app/app.py\", line 22, in parse_count\nValueError: bad";

        Assertions.assertThat(ErrorBodyExtraction.extract(traceback)).isEqualTo(new ErrorCause("", List.of("ValueError: bad"), "parse_count@/app/app.py:22"));
    }

    @Test
    void shouldSummarizeTheRootCause() {
        String express = "<!DOCTYPE html><html><head><title>Error</title></head><body><pre>TypeError: Cannot read properties of undefined (reading &#39;id&#39;)"
                + "<br> &nbsp; &nbsp;at ownerId (/app/app.js:26:46)</pre></body></html>";

        Assertions.assertThat(ErrorBodyExtraction.rootCauseSummary(express, "fallback"))
                .isEqualTo("Error: TypeError: Cannot read properties of undefined (reading 'id') @ ownerId@/app/app.js:26");
        Assertions.assertThat(ErrorBodyExtraction.rootCauseSummary("", "Unexpected code")).isEqualTo("Unexpected code");
        Assertions.assertThat(ErrorBodyExtraction.rootCauseSummary("", null)).isEqualTo(EmptyBody.PLACEHOLDER);
        Assertions.assertThat(ErrorBodyExtraction.rootCauseSummary("{\"title\":\"Bad Request\",\"detail\":\"bad request\"}", null)).isEqualTo("Bad Request");
    }

    @Test
    void shouldSkipVolatileMetadataFieldsInLeafFallbackWithoutEmptyingMetadataOnlyObjects() {
        String withMetadata = """
                {"fault":{"summary":"DB deadlock","serverNode":"eu-west-app-blue","request_id":"req-99","timestamp":"2026-12-16T10:00:00Z"}}""";
        Assertions.assertThat(ErrorBodyExtraction.extract(withMetadata).messages())
                .containsExactly("summary: DB deadlock");
        String nested = """
                {"diagnostic":{"summary":"DB deadlock","serverNode":"eu-west-app-blue","nonce":"abc123"}}""";
        Assertions.assertThat(ErrorBodyExtraction.extract(nested).messages())
                .containsExactly("diagnostic.summary: DB deadlock");
        Assertions.assertThat(ErrorBodyExtraction.extract("{\"timestamp\":\"2026-12-16T10:00:00Z\",\"traceId\":\"abc\"}").messages())
                .containsExactly("timestamp: 2026-12-16T10:00:00Z; traceId: abc");
    }

    @Test
    void shouldExtractStructuredJsonStackFrameObjectsAcrossRuntimes() {
        String jvm = """
                {"error":"NullPointerException","message":"boom","stackTrace":[
                  {"className":"io.ktor.serialization.JsonConverter","methodName":"deserialize","fileName":"JsonConverter.kt","lineNumber":84},
                  {"className":"com.acme.OrderService","methodName":"create","fileName":"src/OrderService.java","lineNumber":42}
                ]}""";
        Assertions.assertThat(ErrorBodyExtraction.extract(jvm).stackFrame())
                .isEqualTo("com.acme.OrderService.create@OrderService.java:42");

        String python = """
                {"error":"ValueError","message":"bad","trace":[
                  {"file":"/app/orders.py","line":42,"function":"create_order"},
                  {"file":"/usr/lib/python3.12/site-packages/starlette/routing.py","line":76,"function":"app"}
                ]}""";
        Assertions.assertThat(ErrorBodyExtraction.extract(python).stackFrame())
                .isEqualTo("create_order@/app/orders.py:42");

        String nodeChunk = """
                {"error":"TypeError","message":"bad","stack":[
                  {"file":"/app/chunks/842.a1b2c3d4.js","line":1,"function":"handler"}
                ]}""";
        Assertions.assertThat(ErrorBodyExtraction.extract(nodeChunk).stackFrame())
                .isEqualTo("handler@/app/chunks/842.HASH.js:1");

        String nonCode = """
                {"error":"UploadError","message":"bad","trace":[{"file":"orders.csv","line":"invalid"}]}""";
        Assertions.assertThat(ErrorBodyExtraction.extract(nonCode).stackFrame()).isEmpty();
    }
}
