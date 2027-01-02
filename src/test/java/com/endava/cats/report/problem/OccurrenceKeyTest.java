package com.endava.cats.report.problem;

import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;

@QuarkusTest
class OccurrenceKeyTest {

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "create@/builds/x/repo/src/orders.py:42|create@src/orders.py:42",
            "create@/app/src/orders.py:42|create@src/orders.py:42",
            "Object.<anonymous>@file:///usr/src/app/src/orders.js:7|Object.<anonymous>@src/orders.js:7",
            "github.com/acme/svc/orders.(*Svc).Create@/go/src/orders/svc.go:12|github.com/acme/svc/orders.(*Svc).Create@orders/svc.go:12",
            "Orders.Api.Create@C:\\build\\src\\Orders\\Api.cs:9|Orders.Api.Create@Orders/Api.cs:9",
            "com.acme.OrderService.create@OrderService.java:42|com.acme.OrderService.create@OrderService.java:42",
            "com.acme.OrderService.create|com.acme.OrderService.create",
            "/app/src/orders.js:10|src/orders.js:10"})
    void shouldKeepTheLastTwoPathSegmentsOfTheFile(String frame, String identity) {
        Assertions.assertThat(OccurrenceKey.frameIdentity(frame)).isEqualTo(identity);
    }

    @Test
    void shouldStripFrameLineNumbersFromStableIdentityAndHandleOverflowingLines() {
        var line10 = new OccurrenceKey("SERVER_ERROR|[500]|server|frame:com.acme.Svc.run@Svc.java:10|code:ISE", "POST /orders", "");
        var line25 = new OccurrenceKey("SERVER_ERROR|[500]|server|frame:com.acme.Svc.run@Svc.java:25|code:ISE", "POST /orders", "");
        var overflow = new OccurrenceKey("SERVER_ERROR|[500]|server|frame:com.acme.Svc.run@Svc.java:99999999999|code:ISE", "POST /orders", "");

        Assertions.assertThat(line10.stableIdentity()).isEqualTo(line25.stableIdentity()).doesNotContain(":10");
        Assertions.assertThat(line10.sameCrashSiteAs(line25)).isTrue();
        Assertions.assertThat(line10.lineDistance(line25)).isEqualTo(15);
        Assertions.assertThat(line10.lineDistance(overflow)).isEqualTo(Integer.MAX_VALUE);
    }

    @Test
    void shouldFollowTypedPrecedenceInDiscriminatorForAppFramesLibraryFramesAndGenericCodes() {
        var appFrame = new ErrorSignature("IllegalStateException", List.of("boom"), "com.acme.Svc.run@Svc.java:42", "IllegalStateException");
        var libFrame = new ErrorSignature("IllegalStateException", List.of("boom"),
                "com.fasterxml.jackson.databind.ObjectMapper.readValue@ObjectMapper.java:3566", "IllegalStateException");
        var specificCode = new ErrorSignature("ORD-17", List.of("Order", "locked"), "", "ORD-17");
        var serverNoFrame = new ErrorSignature("PatternSyntaxException", List.of("Unclosed", "group"), "", "PatternSyntaxException");
        var bare5xxRfc = new ErrorSignature("Internal Error", List.of("Division", "by", "zero"), "", "type-0123456789ab");

        Assertions.assertThat(OccurrenceKey.discriminator(appFrame, 500)).isEqualTo("frame:com.acme.Svc.run@Svc.java|code:IllegalStateException");
        Assertions.assertThat(OccurrenceKey.discriminator(libFrame, 500)).isEqualTo("code:IllegalStateException|message:boom");
        Assertions.assertThat(OccurrenceKey.discriminator(specificCode, 409)).isEqualTo("code:ORD-17");
        Assertions.assertThat(OccurrenceKey.discriminator(serverNoFrame, 500)).isEqualTo("code:PatternSyntaxException|message:Unclosed group");
        Assertions.assertThat(OccurrenceKey.discriminator(bare5xxRfc, 500)).isEqualTo("code:type-0123456789ab|message:Division by zero");
    }

    @Test
    void shouldStripTrailingInlineLineNumbersEvenForPathsWithSpaces() {
        Problem problem = Problem.builder().id("p1").kind(ProblemKind.SERVER_ERROR).title("t").level("error")
                .reasons(List.of("Server error")).testCount(1).occurrences(List.of()).build();
        var occurrence = new Problem.Occurrence("GET /items", List.of(), List.of("Test 1"), List.of(500), List.of("HappyPath"));
        var variant = new Problem.MessageVariant("boom", "", "", List.of("Test 1"), List.of("HappyPath"), "error", null);

        var k1 = OccurrenceKey.message(problem, occurrence, variant, "NullReferenceException: bad input @ Handler.Run@C:/Program Files/My App/Handler.cs:12");
        var k2 = OccurrenceKey.message(problem, occurrence, variant, "NullReferenceException: bad input @ Handler.Run@C:/Program Files/My App/Handler.cs:99");
        Assertions.assertThat(k1).isEqualTo(k2);

        var port1 = OccurrenceKey.message(problem, occurrence, variant, "connection refused for user @ dbhost:5432");
        var port2 = OccurrenceKey.message(problem, occurrence, variant, "connection refused for user @ dbhost:6432");
        Assertions.assertThat(port1).isNotEqualTo(port2);
    }

    @Test
    void shouldHandleTypedKeysRedundantStatusesErrorMessageFamilyAndNonFrameComparisons() {
        Problem errorMsg = Problem.builder().id("p1").kind(ProblemKind.ERROR_MESSAGE).title("t").level("error")
                .reasons(List.of("Unexpected response code: 400")).testCount(1).occurrences(List.of()).build();
        Problem noReasons = errorMsg.toBuilder().reasons(List.of()).build();
        Problem serverErr = errorMsg.toBuilder().kind(ProblemKind.SERVER_ERROR).build();

        var occ500 = new Problem.Occurrence("POST /items", List.of(), List.of("Test 1"), List.of(500), List.of("HappyPath"));
        var occ400 = new Problem.Occurrence("POST /items", List.of(), List.of("Test 1"), List.of(400), List.of("HappyPath"));

        var numericCode = new Problem.MessageVariant("INTERNAL_SERVER_ERROR: db down", "500", "", List.of("Test 1"), List.of("HappyPath"), "error", null);
        var appFrameVariant = new Problem.MessageVariant("boom", "ERR_X", "com.acme.App.run@App.java:14", List.of("Test 1"), List.of("HappyPath"), "error", null);
        var businessCode = new Problem.MessageVariant("bad", "BIZ_42", "", List.of("Test 1"), List.of("HappyPath"), "error", null);
        var genericCode = new Problem.MessageVariant("bad", "IllegalArgumentException", "", List.of("Test 1"), List.of("HappyPath"), "error", null);

        Assertions.assertThat(OccurrenceKey.message(serverErr, occ500, numericCode, "INTERNAL_SERVER_ERROR: db down").problemId())
                .endsWith("|message:db down");
        Assertions.assertThat(OccurrenceKey.message(noReasons, occ400, businessCode, "bad").problemId())
                .contains("ERROR_MESSAGE|[400]||");
        Assertions.assertThat(OccurrenceKey.typed(serverErr, occ500, numericCode)).isEmpty();
        Assertions.assertThat(OccurrenceKey.typed(errorMsg, occ400, genericCode)).isEmpty();
        Assertions.assertThat(OccurrenceKey.typed(errorMsg, occ400, businessCode)).isPresent();
        Assertions.assertThat(OccurrenceKey.typed(serverErr, occ500, appFrameVariant)).isPresent()
                .get().extracting(OccurrenceKey::problemId).asString().contains("frame:com.acme.App.run@App.java:14|code:ERR_X");

        var noFrame = new OccurrenceKey("SERVER_ERROR|[500]||message:boom", "POST /items", "");
        var withFrame = new OccurrenceKey("SERVER_ERROR|[500]||frame:App.java:10|code:X", "POST /items", "");
        var otherOp = new OccurrenceKey("SERVER_ERROR|[500]||frame:App.java:12|code:X", "GET /items", "");

        Assertions.assertThat(noFrame.sameCrashSiteAs(withFrame)).isFalse();
        Assertions.assertThat(withFrame.sameCrashSiteAs(withFrame)).isFalse();
        Assertions.assertThat(withFrame.sameCrashSiteAs(otherOp)).isFalse();
        Assertions.assertThat(noFrame.lineDistance(withFrame)).isEqualTo(Integer.MAX_VALUE);
        Assertions.assertThat(OccurrenceKey.discriminator(new ErrorSignature("500", List.of("boom"), "", "500"), 500))
                .isEqualTo("message:boom");
    }
}
