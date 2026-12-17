package com.endava.cats.report.error.extract;

import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.stream.Stream;

@QuarkusTest
class StackFrameParserTest {

    static Stream<Arguments> traces() {
        return Stream.of(
                Arguments.of("JVM skips the runtime", """
                        java.lang.NullPointerException: boom
                        \tat java.base/java.util.Objects.requireNonNull(Objects.java:233)
                        \tat com.acme.OrderService.create(OrderService.java:88)""", "com.acme.OrderService.create@OrderService.java:88"),
                Arguments.of("JVM prefers the root cause and application frames", """
                        javax.servlet.ServletException: wrapped
                        \torg.glassfish.jersey.servlet.WebComponent.service(WebComponent.java:427)
                        \tcom.acme.CorsFilter.doFilter(CorsFilter.java:29)
                        root cause
                        com.acme.NotFound: missing
                        \torg.springframework.aop.Proxy.invoke(Proxy.java:1)
                        \tcom.acme.Dao.find(Dao.java:41)""", "com.acme.Dao.find@Dao.java:41"),
                Arguments.of("JVM falls back to a library frame", "\tat org.springframework.web.Servlet.run(Servlet.java:7)",
                        "org.springframework.web.Servlet.run@Servlet.java:7"),
                Arguments.of("Node skips internals and node_modules", """
                        TypeError: x
                            at JSON.parse (<anonymous>)
                            at Layer.handle [as handle_request] (/app/node_modules/express/lib/router/layer.js:95:5)
                            at async ownerId (/app/src/x.js:10:5)""", "ownerId@/app/src/x.js:10"),
                Arguments.of("Node anonymous frame", "Error\n    at /app/x.js:3:9", "/app/x.js:3"),
                Arguments.of("Node normalizes content-hashed chunk filenames", """
                        TypeError: boom
                            at handler (/app/.next/server/chunks/842.a1b2c3d4.js:1:9204)""",
                        "handler@/app/.next/server/chunks/842.HASH.js:1"),
                Arguments.of("Node preserves normal source filenames", """
                        TypeError: boom
                            at handler (/app/src/order-service.ts:42:10)""",
                        "handler@/app/src/order-service.ts:42"),
                Arguments.of(".NET skips System frames", """
                        System.FormatException: bad
                           at System.Number.ThrowFormatException[TChar](ReadOnlySpan`1 value)
                           at Shop.Orders.ParseCount(String raw) in /src/Program.cs:line 26""", "Shop.Orders.ParseCount@/src/Program.cs:26"),
                Arguments.of("Python innermost frame is last", """
                        Traceback (most recent call last):
                          File "/usr/local/lib/python3.12/site-packages/starlette/routing.py", line 76, in app
                          File "/app/app.py", line 30, in handler
                          File "/app/app.py", line 22, in parse_count
                          File "/usr/local/lib/python3.12/json/decoder.py", line 9, in decode
                        ValueError: bad""", "parse_count@/app/app.py:22"),
                Arguments.of("Python skips compiled extension frames", """
                        Traceback (most recent call last):
                          File "/app/app/db/repositories/articles.py", line 120, in create_article
                          File "asyncpg/protocol/protocol.pyx", line 201, in bind_execute
                        asyncpg.exceptions.DataError: bad""", "create_article@/app/app/db/repositories/articles.py:120"),
                Arguments.of("Go app and middleware on the same host", """
                        net/http.HandlerFunc.ServeHTTP(...)
                        \t/usr/local/go/src/net/http/server.go:300
                        github.com/acme/router.Serve()
                        \t/app/vendor/github.com/acme/router/router.go:14
                        github.com/gin-gonic/gin.(*Context).Next(...)
                        \t/go/pkg/mod/github.com/gin-gonic/gin@v1.10.0/context.go:185
                        github.com/acme/shop.(*Server).Serve()
                        \t/src/shop/orders.go:31""", "github.com/acme/shop.(*Server).Serve@/src/shop/orders.go:31"),
                Arguments.of("Rust standalone panic", "thread 'main' panicked at src/orders.rs:13:7:\nmissing item", "src/orders.rs:13"),
                Arguments.of("Rust pre-1.73 panic", "thread 'main' panicked at 'index out of bounds: the len is 0', src/orders.rs:42:10", "src/orders.rs:42"),
                Arguments.of("Rust columnless backtrace", """
                        stack backtrace:
                          0: std::panicking::begin_panic
                                at /rustc/abc/library/std/src/panicking.rs:645
                          1: shop::orders::load
                                at src/orders.rs:32""", "shop::orders::load@src/orders.rs:32"),
                Arguments.of("Rust frames outrank generic Node locations", """
                        stack backtrace:
                          0: core::panicking::panic_fmt
                                at /rustc/abc/library/core/src/panicking.rs:55:5
                          1: tokio::task::poll
                                at /home/app/.cargo/registry/src/index/tokio/src/lib.rs:5:4
                          2: shop::orders::load
                                at src/orders.rs:32:9""", "shop::orders::load@src/orders.rs:32"),
                Arguments.of("Go starts after the panic", """
                        panic: boom

                        goroutine 7 [running]:
                        main.recoverer()
                        \t/app/main.go:33 +0x38
                        panic({0x1, 0x2})
                        \t/usr/local/go/src/runtime/panic.go:859 +0x120
                        github.com/gin-gonic/gin.(*Context).Next(...)
                        \t/go/pkg/mod/github.com/gin-gonic/gin@v1.10.0/context.go:185
                        main.(*Server).ownerID(...)
                        \t/app/main.go:23""", "main.(*Server).ownerID@/app/main.go:23"),
                Arguments.of("Ruby skips gems", """
                        actionpack (7.2.4) lib/abstract_controller/base.rb:215:in `process_action'
                        app/controllers/users_controller.rb:27:in `owner_id'""", "owner_id@app/controllers/users_controller.rb:27"),
                Arguments.of("Elixir skips runtime and Phoenix library frames", """
                        ** (KeyError) key :id not found
                            (elixir 1.17.2) lib/map.ex:489: Map.fetch!/2
                            (phoenix 1.7.14) lib/phoenix/router.ex:484: Phoenix.Router.__call__/5
                            (shop 0.1.0) lib/shop_web/controllers/order_controller.ex:42: ShopWeb.OrderController.create/2""",
                        "ShopWeb.OrderController.create/2@lib/shop_web/controllers/order_controller.ex:42"),
                Arguments.of("PHP skips vendor", """
                        #0 /var/www/vendor/laravel/framework/src/Router.php(12): handle()
                        #1 /var/www/app/Http/Controllers/UserController.php(42): find()""", "find@/var/www/app/Http/Controllers/UserController.php:42"));
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("traces")
    void shouldFindTheCrashSite(String name, String trace, String expected) {
        Assertions.assertThat(StackFrameParser.crashSite(trace)).isEqualTo(expected);
    }

    @Test
    void shouldReturnNothingWithoutFramesOrWithRuntimeFramesOnly() {
        Assertions.assertThat(StackFrameParser.parse("Error at line 5 of the request")).isEmpty();
        Assertions.assertThat(StackFrameParser.parse("Order 42 failed at 2026-11-13T10:00:00Z")).isEmpty();
        Assertions.assertThat(StackFrameParser.crashSite("\tat java.lang.Thread.run(Thread.java:1583)")).isEmpty();
    }

    @Test
    void shouldRetainPanicMessageAndFindTheCallerWhenALibraryPanics() {
        String panic = """
                thread 'worker' (673) panicked at /home/app/.cargo/registry/src/lib.rs:2:5:
                Invalid item
                stack backtrace:
                  0: shop::load
                        at src/items.rs:78:3""";
        Assertions.assertThat(StackFrameParser.parse(panic)).hasValueSatisfying(trace -> {
            Assertions.assertThat(trace.message(panic)).isEqualTo("Invalid item");
            Assertions.assertThat(trace.frame()).isEqualTo("shop::load@src/items.rs:78");
        });
        Assertions.assertThat(StackFrameParser.crashSite("HTTP error at src/items.rs:5")).isEmpty();
        String legacyPanic = "thread 'main' panicked at 'index out of bounds', src/orders.rs:42:10";
        Assertions.assertThat(StackFrameParser.parse(legacyPanic)).hasValueSatisfying(trace -> {
            Assertions.assertThat(trace.message(legacyPanic)).isEqualTo("index out of bounds");
            Assertions.assertThat(trace.frame()).isEqualTo("src/orders.rs:42");
        });
    }

    @Test
    void shouldTakeThePythonExceptionLineAfterTheTraceback() {
        String text = """
                Traceback (most recent call last):
                  File "/app/app.py", line 22, in parse_count
                    return int(raw)
                ValueError: invalid literal""";

        Assertions.assertThat(StackFrameParser.parse(text)).hasValueSatisfying(trace ->
                Assertions.assertThat(trace.message(text)).isEqualTo("ValueError: invalid literal"));
    }

    @ParameterizedTest
    @CsvSource({
            "com.fasterxml.jackson.databind.ObjectMapper.readValue@ObjectMapper.java:3566, true",
            "org.springframework.web.servlet.FrameworkServlet.service@FrameworkServlet.java:885, true",
            "java.lang.Integer.parseInt@Integer.java:686, true",
            "handle@node_modules/express/lib/router/layer.js:95, true",
            "node:internal/main:10, true",
            "decode@site-packages/pydantic/main.py:42, true",
            "Phoenix.Router.call@lib/phoenix/router.ex:10, true",
            "io.ktor.serialization.JsonConverter.deserialize@JsonConverter.kt:84, true",
            "Newtonsoft.Json.JsonSerializer.Deserialize@JsonSerializer.cs:120, true",
            "rocket::router::route@src/router.rs:55, true",
            "actix_web::service::call@src/service.rs:88, true",
            "tower_http::trace::on_response@src/trace.rs:42, true",
            "serde_json::de::from_str@src/de.rs:120, true",
            "axum_core::extract::from_request@src/extract.rs:19, true",
            "io.opentelemetry.api.trace.Span.end@Span.java:77, true",
            "org.http4k.core.HttpHandler.invoke@HttpHandler.kt:12, true",
            "HotChocolate.Execution.RequestExecutor.ExecuteAsync@RequestExecutor.cs:95, true",
            "MongoDB.Driver.MongoCollectionImpl.FindAsync@MongoCollectionImpl.cs:210, true",
            "github.com/gin-gonic/gin.(*Context).Next@context.go:185, true",
            "gorm.io/gorm.(*DB).First@finisher_api.go:129, true",
            "serve@bun:main:14, true",
            "read@ext:deno_http/01_http.js:50, true",
            "handle@https://deno.land/std@0.220.0/http/server.ts:40, true",
            "Ash.Query.for_read@lib/ash/query.ex:42, true",
            "com.acme.orders.OrderService.create@OrderService.java:42, false",
            "shop::orders::create@src/orders.rs:42, false",
            "github.com/acme/shop.(*Server).Serve@orders.go:31, false",
            "Application.start@Application.java:10, false",
            "Task.run@src/task.ts:12, false",
            "System.import@/app/src/loader.js:12, false",
            "$$render@/app/src/App.js:22, false",
            "reactor.Run@/app/reactor/run.go:19, false",
            "createOrder@src/orders/controller.ts:18, false",
            "parse_order@app/orders/views.py:27, false"
    })
    void shouldClassifyLibraryAndApplicationFrames(String frame, boolean expectedLibrary) {
        Assertions.assertThat(StackFrameParser.isLibraryFrame(frame)).isEqualTo(expectedLibrary);
    }
}
