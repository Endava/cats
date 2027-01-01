package com.endava.cats.report.error.mask;

import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

@QuarkusTest
class GenericMasksTest {

    @ParameterizedTest
    @MethodSource("provideNormalizeErrorMessageTestCases")
    void testNormalizeErrorMessage(String input, String expected) {
        assertThat(GenericMasks.normalizeErrorMessage(input)).isEqualTo(expected);
    }

    private static Stream<Arguments> provideNormalizeErrorMessageTestCases() {
        return Stream.of(
                Arguments.of("time=1.092e-05, 7E+08, -0.5e4", "time=NUM, NUM, NUM"),
                Arguments.of("length 3-512", "length NUM-NUM"),
                Arguments.of("application/json and text/plain", "application/json and text/plain"),
                Arguments.of("value " + "9".repeat(42), "value NUM"),
                Arguments.of("value " + "AB12".repeat(9), "value HASH"),
                Arguments.of("v" + "ab12".repeat(9), "v" + "ab12".repeat(9)),
                Arguments.of("at 2026-12-15 18:30:00.123 +0000 UTC.", "at TIMESTAMP."),
                Arguments.of("at 2026-12-15 18:30:00.123456", "at TIMESTAMP"),
                Arguments.of("at 2026-12-15 18:30:00-03:30", "at TIMESTAMP"),
                Arguments.of("at 2026-12-15T18:30:00Z.", "at TIMESTAMP."),
                Arguments.of("ref 01ARZ3NDEKTSV4RRFFQ69G5FAV", "ref HASH"),
                Arguments.of("ref 01arz3ndektsv4rrffq69g5fav", "ref HASH"),
                Arguments.of("ref 01arz3NDEKTSV4RRFFQ69G5FAV", "ref HASH"),
                Arguments.of("ref 81ARZ3NDEKTSV4RRFFQ69G5FAV", "ref HASH"),
                Arguments.of("ref 01ARZ3NDEKTSV4RRFFQ69G5FAI", "ref HASH"),
                Arguments.of("request_id: req_9xK2mP4qR7vL", "request_id: HASH"),
                Arguments.of("trace_id: 1-67891233-abcdef012345678912345678", "trace_id: HASH"),
                Arguments.of("correlationId=V1StGXR8_Z5jdHi6B-myT", "correlationId=HASH"),
                Arguments.of("span-id: 'q932kvLy_0'", "span-id: 'HASH'"),
                Arguments.of("request_id: missing", "request_id: missing"),
                Arguments.of("id: ORDER_MISSING_2", "id: ORDER_MISSING_2"),
                Arguments.of("request_id: INVALID_REQUEST", "request_id: INVALID_REQUEST"),
                Arguments.of("failure V1StGXR8_Z5jdHi6B-myT", "failure V1StGXR8_Z5jdHi6B-myT"),
                Arguments.of("Document not found: '507f1f77bcf86cd799439011'", "Document not found: 'HASH'"),
                Arguments.of("Invalid ObjectId \"a1b2c3d4e5f60718\".", "Invalid ObjectId \"HASH\"."),
                Arguments.of("id: '507f1f77bcf86cd799439011'", "id: 'HASH'"),
                Arguments.of("ID: a35c504af839de4c", "ID: HASH"),
                Arguments.of("traceId 1234567890ABCDEF", "traceId HASH"),
                Arguments.of("Record '507f1f77bcf86cd799439011' failed", "Record 'HASH' failed"),
                Arguments.of("Record 'a1B2c3d4e5f60718' failed", "Record 'HASH' failed"),
                Arguments.of("Record 'abcdefabcdefabcd' failed", "Record 'abcdefabcdefabcd' failed"),
                Arguments.of("Rule '78fd4de66d307283'", "Rule '78fd4de66d307283'"),
                Arguments.of("Record 'a1b2c3d4' failed", "Record 'a1b2c3d4' failed"),
                Arguments.of("code 1234567890ABCDEF", "code 1234567890ABCDEF"),
                Arguments.of("No document 507f1f77BCF86cd799439011 in orders", "No document HASH in orders"),
                Arguments.of("No document 507f1f77bcf86cd79943901 in orders", "No document 507f1f77bcf86cd79943901 in orders"),
                Arguments.of("Offset abcdefabcdefabcdefabcdef", "Offset abcdefabcdefabcdefabcdef"),
                Arguments.of("container 4f1c2b9a7d3e failed and span: 1a2b3c4d5e6f7a8b", "container HASH failed and span: HASH"),
                Arguments.of("commit_id=0a1b2c3d4e5f6a7b", "commit_id=HASH"),
                Arguments.of("Rule 78fd4de66d307283 and step 4f1c2b9a7d3e", "Rule 78fd4de66d307283 and step 4f1c2b9a7d3e"),
                Arguments.of("span deadbeefcafe", "span deadbeefcafe"),
                Arguments.of("Wed Dec 16 15:22:05 GMT 2026", "TIMESTAMP"),
                Arguments.of("Wed, 16 Dec 2026 15:22:05 GMT", "TIMESTAMP"),
                Arguments.of("Tue Dec 15 2026 18:30:00 GMT+0000 (Coordinated Universal Time)", "TIMESTAMP"),
                Arguments.of("Tue Dec 15 2026 18:30:00 GMT-0500.", "TIMESTAMP."),
                Arguments.of("[Lorg.acme.Flag;@51f8738a", "[Lorg.acme.Flag;@HASH"),
                Arguments.of("<Order object at 0x7f8b1c2d3e40>", "<Order object at 0xHASH>"),
                Arguments.of("byte 0xFF and ptr 0xc0001a2b40", "byte 0xFF and ptr 0xHASH"),
                Arguments.of("dial tcp [fe80::a1b2:c3d4]:5432 failed", "dial tcp [IP]:NUM failed"),
                Arguments.of("connect [::1]:8080 and 2001:db8::1 and ::ffff:10.0.0.5", "connect [IP]:NUM and IP and IP"),
                Arguments.of("full 2001:0db8:85a3:0000:0000:8a2e:0370:7334", "full IP"),
                Arguments.of("Cafe::Babe and std::io::Error at 12:34:56", "Cafe::Babe and std::io::Error at NUM:NUM:NUM"),
                Arguments.of("token eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3OCJ9.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c invalid", "token HASH invalid"),
                Arguments.of("123E4567-E89B-12D3-A456-426614174000", "UUID"),
                Arguments.of("uri=/items/%E0%B0%9C", "uri=PATH"),
                Arguments.of("Error 404: File not found at /path/to/file", "Error NUM: File not found at PATH"),
                Arguments.of("Error: UUID 123e4567-e89b-12d3-a456-426614174000 not found", "Error: UUID UUID not found"),
                Arguments.of("Error: Hash 1234567890abcdef1234567890abcdef12345678 not found", "Error: Hash HASH not found"),
                Arguments.of("Error: Unable to access https://example.com/resource", "Error: Unable to access URL"),
                Arguments.of("Error: File not found at /path/to/file", "Error: File not found at PATH"),
                Arguments.of("Error: Event occurred at 2023-10-01T12:34:56", "Error: Event occurred at TIMESTAMP"),
                Arguments.of("failed on pod orders-7d9f8b6c5-xk2pq", "failed on pod orders-HASH"),
                Arguments.of("session Qx7vB2mK9pLz expired", "session HASH expired"),
                Arguments.of("Deadlock (txn 0x7f3a9c2b)", "Deadlock (txn HASH)"),
                Arguments.of("Error ref: ERR-9f8a7b", "Error ref: HASH"),
                Arguments.of("Timeout after 30012ms, 1.5s and 512MiB", "Timeout after NUMms, NUMs and NUMMiB"),
                Arguments.of("Task 0x80070005 failed", "Task 0x80070005 failed"),
                Arguments.of("Unsupported cipher AES256GCM in utf8mb4 x509v3", "Unsupported cipher AES256GCM in utf8mb4 x509v3"),
                Arguments.of("Rule R101 and worker pool-3-thread-7 and step2", "Rule R101 and worker pool-NUM-thread-NUM and step2"),
                Arguments.of("Job step2 failed in sha256WithRSAEncryption", "Job step2 failed in sha256WithRSAEncryption"),
                Arguments.of("0 Run 0x0000000104a2b3c4 Orders.create + 180", "NUM Run 0xHASH Orders.create + NUM"),
                Arguments.of("SIGSEGV at 0x0000000000000000 and 0x7fff5fbff8a0", "SIGSEGV at 0x0000000000000000 and 0xHASH"),
                Arguments.of("Payment failed for cus_Pq9xL4mN2k and ord_9f8a7b6c5d and pi_3MtwBwLkdIwHu7ix28a3tqPa",
                        "Payment failed for cus_HASH and ord_HASH and pi_HASH"),
                Arguments.of("TypeID user_01h455vb4pex5vsknk084sn02q and invoice-01ARZ3NDEKTSV4RRFFQ69G5FAV",
                        "TypeID user_HASH and invoice-HASH"),
                Arguments.of("ObjectId obj_507f1f77bcf86cd799439011 and order-00000000000000000000a1b2",
                        "ObjectId obj_HASH and order-HASH"),
                Arguments.of("Long prefix customer_9f8a7b6c5d and ord-8f4a2c9b1e3d and session-3MtwBwLkdIwHu7ix28a3tqPa",
                        "Long prefix customer_HASH and ord-HASH and session-HASH"),
                Arguments.of("Code err_InvalidInput and user_v2Service and api_oauth2Token",
                        "Code err_InvalidInput and user_v2Service and api_oauth2Token"),
                Arguments.of("Fields user_AddressLine1 and json_SchemaDraft07 and auth_OAuth2Provider",
                        "Fields user_AddressLine1 and json_SchemaDraft07 and auth_OAuth2Provider"),
                Arguments.of("Static XEL-4040 and ERR_INVALID_TOKEN and sha-256bitkey and aes-256gcm128 and order_pending",
                        "Static XEL-NUM and ERR_INVALID_TOKEN and sha-256bitkey and aes-256gcm128 and order_pending"),
                Arguments.of("Wed, 16 Dec 2026 15:22:05 +0200 and Wed, 16 Dec 2026 15:22:05 +02",
                        "TIMESTAMP and Wed, NUM Dec NUM NUM:NUM:NUM NUM"),
                Arguments.of("Tue Dec 15 2026 18:30:00 GMT+0000 (123) and Tue Dec 15 2026 18:30:00 GMT+0000 (ab)",
                        "TIMESTAMP (NUM) and TIMESTAMP (ab)"),
                Arguments.of("Mon Jan NUM NUM:NUM:NUM UTC NUM and Foo Jan 15 2026",
                        "TIMESTAMP and Foo Jan NUM NUM"),
                Arguments.of("bad ipv6 2001::db8::1 and ::ffff:999.1.1 and 2001:db8::1.2 and 12345::1 and ::1",
                        "bad ipv6 NUM::db8::NUM and ::ffff:NUM.NUM and NUM:db8::NUM and NUM::NUM and ::NUM"),
                Arguments.of("compressed 2001:db8::1:2 and ::1:2:3 and 2001:db8:1:2:3:4:5:6:7:8",
                        "compressed IP and IP and NUM:db8:NUM:NUM:NUM:NUM:NUM:NUM:NUM:NUM"),
                Arguments.of("trace_id: NUM and task 0x80070005-E_ACCESSDENIED and task 0x00070005",
                        "trace_id: HASH and task 0x80070005-E_ACCESSDENIED and task HASH"),
                Arguments.of("bad ulid user_01ARZ3NDEKTSV4RRFFQ69G5FAI and short ref: abc1",
                        "bad ulid user_HASH and short ref: abc1")
        );
    }

    @Test
    void shouldNormalizeForClusteringWithQuoteMasking() {
        String result = GenericMasks.normalizeForClustering("Order '507f1f77bcf86cd799439011' failed at 2026-12-15T18:30:00Z");
        assertThat(result).contains("TIMESTAMP").contains("HASH");
    }

    @ParameterizedTest
    @CsvSource({
            "https://api.test/errors/550e8400-e29b-41d4-a716-446655440000/conflict, https://api.test/errors/{id}/conflict",
            "https://api.test/errors/orders/987654321, https://api.test/errors/orders/{id}",
            "https://api.test/errors/01HZX3NDEKTSV4RRFFQ69G5FAV, https://api.test/errors/{id}",
            "https://api.test/problems/101, https://api.test/problems/101",
            "https://tools.ietf.org/html/rfc9110#section-15.5.1, https://tools.ietf.org/html/rfc9110#section-15.5.1",
            "urn:problem:out-of-stock, urn:problem:out-of-stock"})
    void shouldMaskOnlyPerOccurrenceSegmentsOfProblemTypes(String uri, String expected) {
        assertThat(GenericMasks.stableTypeUri(uri)).isEqualTo(expected);
    }

    @Test
    void shouldMaskLabelledReferencesEvenWhenPrecededByWords() {
        assertThat(GenericMasks.normalizeErrorMessage("failed job: abc-123 and txid=99ab12"))
                .isEqualTo("failed job: HASH and txid=HASH");
    }
}
