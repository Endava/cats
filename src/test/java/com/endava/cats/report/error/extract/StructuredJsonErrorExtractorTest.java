package com.endava.cats.report.error.extract;

import com.endava.cats.config.FingerprintingConfig;
import com.endava.cats.config.FingerprintingContext;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.List;
import java.util.Optional;
import java.util.Set;

@QuarkusTest
class StructuredJsonErrorExtractorTest {

    private final StructuredJsonErrorExtractor extractor = new StructuredJsonErrorExtractor();

    @Test
    void shouldIgnoreNonJsonAndEmptyArrayAndPrimitiveArrayAndObjectArrayRoots() {
        Assertions.assertThat(extractor.extract("plain error text")).isEmpty();
        Assertions.assertThat(extractor.extract("[]")).isEmpty();
        Assertions.assertThat(extractor.extract("[1, {\"a\":2}]")).isEmpty();
        Assertions.assertThat(extractor.extract("[{\"error\":\"BAD_REQ\",\"message\":\"Invalid id\"}]"))
                .isPresent()
                .get()
                .satisfies(cause -> {
                    Assertions.assertThat(cause.errorType()).isEqualTo("BAD_REQ");
                    Assertions.assertThat(cause.messages()).containsExactly("Invalid id");
                });
        Assertions.assertThat(extractor.extract("[\"first error\",\"second error\"]"))
                .isPresent()
                .get()
                .satisfies(cause -> Assertions.assertThat(cause.messages()).containsExactly("first error", "second error"));
    }

    @Test
    void shouldSplitRubyInspectionErrorTypeWithQuotedAndUnquotedDetails() {
        String quoted = "{\"error\":\"#<KeyError: \\\"key not found: :owner\\\">\"}";
        Optional<ErrorCause> quotedCause = extractor.extract(quoted);
        Assertions.assertThat(quotedCause).isPresent();
        Assertions.assertThat(quotedCause.get().errorType()).isEqualTo("KeyError");
        Assertions.assertThat(quotedCause.get().messages()).containsExactly("key not found: :owner");

        String withMessage = "{\"error\":\"#<RuntimeError: boom>\",\"message\":\"Explicit message\"}";
        Optional<ErrorCause> withMsgCause = extractor.extract(withMessage);
        Assertions.assertThat(withMsgCause).isPresent();
        Assertions.assertThat(withMsgCause.get().errorType()).isEqualTo("RuntimeError");
        Assertions.assertThat(withMsgCause.get().messages()).containsExactly("Explicit message");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "src/com/acme/OrderService.java | com.acme.OrderService | create | 42 | OrderService.java",
            "OrderService.kt | com.acme.OrderService | create | 19 | OrderService.kt",
            "app/service.py | OrderService | create | 15 | service.py",
            "app/handler.js | OrderHandler | handle | 88 | handler.js",
            "app/handler.ts | '' | '' | 91 | handler.ts",
            "pkg/orders/store.go | store | Save | 77 | store.go",
            "app/models/order.rb | Order | save | 33 | order.rb",
            "src/orders.rs | orders | create | 55 | orders.rs",
            "Services/OrderService.cs | OrderService | Create | 64 | OrderService.cs",
            "lib/orders.ex | Orders | create | 21 | orders.ex",
            "app/Http/OrderController.php | App\\\\OrderController | {closure:app/Http/OrderController.php:12} | 12 | OrderController.php"
    })
    void shouldExtractCrashSiteFromStructuredLanguageFrames(String file, String cls, String fn, String line, String expectedFile) {
        String json = """
                {
                  "error": "InternalError",
                  "message": "boom",
                  "stack_trace": [
                    {"file": "%s", "class": "%s", "function": "%s", "line": %s}
                  ]
                }
                """.formatted(file, cls, fn, line);

        Optional<ErrorCause> cause = extractor.extract(json);
        Assertions.assertThat(cause).isPresent();
        Assertions.assertThat(cause.get().stackFrame()).contains(expectedFile);
    }

    @Test
    void shouldHandleRailsObjectTraceArrayTraceAndUnrecognizedFrameEntries() {
        String railsTrace = """
                {
                  "exception": "NoMethodError",
                  "traces": {
                    "Application Trace": [
                      {"trace": "app/controllers/orders_controller.rb:18:in 'create'"}
                    ]
                  }
                }
                """;
        Assertions.assertThat(extractor.extract(railsTrace))
                .isPresent()
                .get()
                .satisfies(c -> Assertions.assertThat(c.stackFrame()).contains("orders_controller.rb"));

        String mixedFrames = """
                {
                  "error": "Err",
                  "message": "msg",
                  "backtrace": [
                    {"file": ""},
                    {"file": "noext", "line": 10},
                    {"file": "foo.unknown", "line": 10},
                    {"file": "foo.java", "line": "abc"},
                    {"file": "foo.java", "class": "", "function": "solo", "line": 10},
                    "at com.acme.Foo.bar(Foo.java:25)"
                  ]
                }
                """;
        Assertions.assertThat(extractor.extract(mixedFrames))
                .isPresent()
                .get()
                .satisfies(c -> Assertions.assertThat(c.stackFrame()).contains("Foo.java"));
    }

    @Test
    void shouldRecoverTruncatedJsonBodiesAndRespectIgnoredFields() {
        Assertions.assertThat(extractor.extract("[{\"broken\":")).isEmpty();

        String truncatedValidation = "{\"error\":\"VALIDATION\",\"errors\":[{\"field\":\"email\",\"message\":\"must be valid\"},{\"field\":\"age\"";
        Assertions.assertThat(extractor.extract(truncatedValidation))
                .isPresent()
                .get()
                .satisfies(c -> {
                    Assertions.assertThat(c.errorType()).isEqualTo("VALIDATION");
                    Assertions.assertThat(c.messages()).isNotEmpty();
                });

        FingerprintingConfig cfg = new FingerprintingConfig(List.of(), List.of(), Set.of("ignoredField"), Set.of());
        try (var _ = FingerprintingContext.use(cfg)) {
            String truncatedObj = "{\"ignoredField\":\"noise\",\"error\":\"NPE\",\"detail\":\"Null user\",\"rest\":\"cut";
            Optional<ErrorCause> cause = extractor.extract(truncatedObj);
            Assertions.assertThat(cause).isPresent();
            Assertions.assertThat(cause.get().errorType()).isEqualTo("NPE");
            Assertions.assertThat(cause.get().messages()).containsExactly("Null user");
        }

        String truncatedTraceOnly = "{\"trace\":\"java.lang.IllegalStateException: broken state\\n\\tat com.acme.Svc.run(Svc.java:14)\\n\\tat cut";
        Optional<ErrorCause> traceOnly = extractor.extract(truncatedTraceOnly);
        Assertions.assertThat(traceOnly).isPresent();
        Assertions.assertThat(traceOnly.get().messages()).anyMatch(m -> m.contains("broken state"));
        Assertions.assertThat(traceOnly.get().stackFrame()).contains("Svc.java");

        Assertions.assertThat(extractor.extract("{\"cut\":")).isEmpty();
    }
}
