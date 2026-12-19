package com.endava.cats.report.error.extract;

import com.endava.cats.config.FingerprintingContext;
import org.apache.commons.lang3.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds stack traces of the JVM, Node.js, .NET, Python, Go, Rust, Ruby, Elixir and PHP in error text and picks the frame that
 * identifies the crash site, normalized to {@code function@file:line}.
 * <p>
 * Frames of the language runtime are never picked. Library and framework frames are picked only when the trace holds
 * no application frame, which happens when the body is cut before the application frames. The syntaxes are tried in
 * table order. Rust comes before Node since both use {@code at file:line:column}.
 */
public final class StackFrameParser {
    private static final Pattern NEVER = Pattern.compile("[^\\s\\S]");
    private static final Pattern PARAGRAPH_BREAK = Pattern.compile("\\n\\s*\\n");
    private static final Pattern TRACEBACK_HEADER = Pattern.compile("(?i)traceback \\(most recent call last\\):?");
    private static final Pattern INDENTED_FRAME_LINE = Pattern.compile("(?m)^[ \\t]+at\\s");
    private static final Pattern TRAILING_LINE = Pattern.compile(":\\d+$");
    private static final Pattern BUNDLE_HASH_CANDIDATE = Pattern.compile("([.-])([0-9a-fA-F]{8,})(?=\\.)");
    private static final Pattern JS_EXTENSION = Pattern.compile("\\.[mc]?[jt]sx?$");
    private static final Set<String> BUNDLE_QUALIFIERS = Set.of(
            "min", "chunk", "bundle", "module", "esm", "cjs", "umd", "prod", "dev");
    private static final List<FrameSyntax> EXTENSIONLESS_SYNTAXES = List.of(
            FrameSyntax.JVM, FrameSyntax.DOTNET, FrameSyntax.NODE, FrameSyntax.PYTHON, FrameSyntax.GO, FrameSyntax.RUST);
    private static final Map<String, FrameSyntax> SYNTAX_BY_EXTENSION = Map.ofEntries(
            Map.entry(".java", FrameSyntax.JVM), Map.entry(".kt", FrameSyntax.JVM), Map.entry(".kts", FrameSyntax.JVM),
            Map.entry(".scala", FrameSyntax.JVM), Map.entry(".groovy", FrameSyntax.JVM), Map.entry(".clj", FrameSyntax.JVM),
            Map.entry(".cs", FrameSyntax.DOTNET), Map.entry(".fs", FrameSyntax.DOTNET), Map.entry(".vb", FrameSyntax.DOTNET),
            Map.entry(".rs", FrameSyntax.RUST),
            Map.entry(".js", FrameSyntax.NODE), Map.entry(".mjs", FrameSyntax.NODE), Map.entry(".cjs", FrameSyntax.NODE),
            Map.entry(".ts", FrameSyntax.NODE), Map.entry(".tsx", FrameSyntax.NODE), Map.entry(".jsx", FrameSyntax.NODE),
            Map.entry(".py", FrameSyntax.PYTHON), Map.entry(".pyx", FrameSyntax.PYTHON),
            Map.entry(".go", FrameSyntax.GO),
            Map.entry(".rb", FrameSyntax.RUBY),
            Map.entry(".ex", FrameSyntax.ELIXIR), Map.entry(".exs", FrameSyntax.ELIXIR),
            Map.entry(".php", FrameSyntax.PHP));

    private StackFrameParser() {
    }

    /**
     * Finds the stack trace in the given text.
     *
     * @param text the error text
     * @return the trace, or empty when the text holds no recognizable stack frame
     */
    static Optional<StackTrace> parse(String text) {
        if (StringUtils.isBlank(text)) {
            return Optional.empty();
        }
        return Arrays.stream(FrameSyntax.values()).map(syntax -> syntax.trace(text)).flatMap(Optional::stream).findFirst();
    }

    /**
     * Returns the crash-site frame of the given text.
     *
     * @param text the error text
     * @return the frame as {@code function@file:line}, or empty
     */
    static String crashSite(String text) {
        return parse(text).map(StackTrace::frame).orElse("");
    }

    /**
     * Tells whether a rendered stack frame ({@code function@file:line}) belongs to a library, framework, or runtime
     * rather than application code. Library-only frames must not drop the error message when building comparison keys.
     *
     * @param frame the rendered frame string
     * @return {@code true} if the frame matches any known library or runtime pattern
     */
    public static boolean isLibraryFrame(String frame) {
        if (StringUtils.isBlank(frame)) {
            return false;
        }
        String location = TRAILING_LINE.matcher(frame.strip()).replaceFirst("");
        String fileLocation = location.contains("@") ? location : "@" + location;
        return syntaxesFor(location).stream()
                .anyMatch(syntax -> syntax.origin(location) != Origin.APPLICATION
                        || (!location.equals(fileLocation) && syntax.origin(fileLocation) != Origin.APPLICATION));
    }

    private static List<FrameSyntax> syntaxesFor(String location) {
        String lower = location.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot > lower.lastIndexOf('/') && dot > lower.lastIndexOf('\\')) {
            FrameSyntax matched = SYNTAX_BY_EXTENSION.get(lower.substring(dot));
            if (matched != null) {
                return List.of(matched);
            }
        }
        return EXTENSIONLESS_SYNTAXES;
    }

    /**
     * A stack trace found in a text.
     *
     * @param start the index of the first frame
     * @param end   the index after the last frame
     * @param frame the crash-site frame as {@code function@file:line}, or empty when all frames belong to the runtime
     * @param reason inline panic reason when the message occurs inside the frame
     */
    record StackTrace(int start, int end, String frame, String reason) {

        /**
         * Returns the error message that goes with the trace: the first paragraph before it, or, for Python
         * tracebacks that put the exception after the frames, the first line after it that is not indented.
         *
         * @param text the text the trace was found in
         * @return the message, or empty
         */
        String message(String text) {
            if (reason != null) {
                return reason;
            }
            String before = PARAGRAPH_BREAK.splitAsStream(INDENTED_FRAME_LINE.split(text.substring(0, start), 2)[0]).map(String::strip)
                    .filter(StringUtils::isNotEmpty).findFirst().orElse("");
            if (!before.isEmpty() && !TRACEBACK_HEADER.matcher(before).matches()) {
                return before;
            }
            return text.substring(end).lines().filter(StringUtils::isNotBlank)
                    .filter(line -> !Character.isWhitespace(line.charAt(0))).findFirst().map(String::strip).orElse(before);
        }
    }

    private enum Origin {RUNTIME, LIBRARY, APPLICATION}

    private record Frame(String function, String file, String line, Origin origin) {

        String render() {
            String location = file.isEmpty() ? "" : file + (line.isEmpty() ? "" : ":" + line);
            if (function.isEmpty() || location.isEmpty()) {
                return function + location;
            }
            return function + "@" + location;
        }
    }

    private enum FrameSyntax {
        JVM("(?m)(?:\\bat\\s+|^[ \\t]+)(?:[\\w.$@-]+/{1,2})?(?<fn>[A-Za-z_$][\\w$]*(?:\\.[\\w$<>-]+)+)"
                + "\\((?:(?<file>[\\w$.-]+\\.(?:java|kt|kts|scala|groovy|clj)):(?<line>\\d+)|Native Method|Unknown Source|<generated>)\\)",
                "^(?:java|jdk|sun|com\\.sun)\\.",
                "^(?:org\\.springframework|org\\.apache|org\\.hibernate|org\\.glassfish|org\\.jboss|org\\.eclipse|org\\.h2"
                        + "|org\\.postgresql|org\\.mariadb|org\\.slf4j|org\\.jooq|org\\.jdbi|org\\.mybatis|org\\.mongodb"
                        + "|org\\.redisson|org\\.bouncycastle|org\\.flywaydb|org\\.quartz|org\\.springdoc|org\\.keycloak"
                        + "|org\\.http4k|org\\.jetbrains\\.exposed|org\\.axonframework|liquibase|graphql"
                        + "|com\\.fasterxml|com\\.google|com\\.zaxxer|com\\.mysql|com\\.amazonaws|com\\.azure|com\\.nimbusds"
                        + "|com\\.linecorp\\.armeria|software\\.amazon|io\\.netty|io\\.quarkus|io\\.vertx|io\\.smallrye"
                        + "|io\\.undertow|io\\.micronaut|io\\.ktor|io\\.javalin|io\\.helidon|io\\.dropwizard|io\\.grpc"
                        + "|io\\.lettuce|io\\.jsonwebtoken|io\\.opentelemetry|io\\.micrometer|io\\.github\\.resilience4j"
                        + "|io\\.swagger|io\\.pekko|io\\.temporal|jakarta|javax|reactor|kotlin|kotlinx|scala|akka|zio"
                        + "|cats\\.effect|play\\.api|ch\\.qos|net\\.bytebuddy)\\.|\\$\\$|\\$Proxy",
                "(?m)^\\s*(?:Caused by:|root cause)", false),
        DOTNET("\\bat\\s+(?<fn>[\\w.`<>$+\\[\\],|]+)\\((?!Native Method\\)|Unknown Source\\))(?:[^():\\n]*\\s[^():\\n]*)?\\)"
                + "(?:\\s+in\\s+(?<file>[^\\n]+?):line\\s+(?<line>\\d+))?",
                "^System\\.",
                "^(?:Microsoft\\.|Newtonsoft\\.|Npgsql\\.|Dapper\\.|AutoMapper\\.|FluentValidation\\.|Polly\\.|Serilog\\."
                        + "|Grpc\\.|FastEndpoints\\.|Swashbuckle\\.|MediatR\\.|MassTransit\\.|StackExchange\\.Redis\\."
                        + "|EntityFramework|MongoDB\\.|MySqlConnector\\.|Oracle\\.ManagedDataAccess\\.|Azure\\.|Amazon\\."
                        + "|AWSSDK\\.|Hangfire\\.|Quartz\\.|Refit\\.|RestSharp\\.|Carter\\.|HotChocolate\\.|GraphQL\\."
                        + "|OpenTelemetry\\.|Duende\\.|IdentityServer|Autofac\\.|Castle\\.DynamicProxy\\.|lambda_method)",
                null, false),
        RUST("(?m)(?:^\\h*(?:thread '[^'\\r\\n]+' (?:\\(\\d+\\) )?)?panicked at (?:'(?<reason>[^\\r\\n]*?)',\\h+)?|^\\h*\\d+:\\h+(?<fn>\\S+)\\h*\\R\\h+at )"
                + "(?<file>[^\\r\\n:',]+\\.rs):(?<line>\\d+)(?::\\d+)?:?\\h*",
                "^(?:std::|core::|alloc::|__rust)|/rustc/",
                "/\\.?cargo/registry/|/vendor/|^(?:tokio|actix|axum|hyper|tower|serde|sqlx|sea_orm|sea_query|rocket|warp"
                        + "|poem|salvo|tonic|reqwest|diesel|deadpool|bb8|r2d2|redis|futures|async_trait|tracing|opentelemetry"
                        + "|aws_sdk|aws_smithy|async_graphql|utoipa|jsonwebtoken|lapin|rdkafka)(?:_[a-z0-9_]+)?::", null, false),
        NODE("\\bat\\s+(?:async\\s+)?(?:new\\s+)?(?:(?<fn>[^\\s()]+)(?:\\s\\[as\\s[^\\]]+])?\\s\\()?"
                + "(?<file>(?:file://)?(?=[^\\s()]*(?:[/\\\\]|\\.[A-Za-z]))[^\\s()]+?):(?<line>\\d+):\\d+\\)?",
                "@(?:node:|bun:|ext:(?:deno_|core/)|internal/|<anonymous>|native\\b)",
                "node_modules|@(?:https?://deno\\.land/|jsr:|npm:)", null, false),
        PYTHON("File \"(?<file>[^\"\\n]+)\",\\s+line (?<line>\\d+),\\s+in (?<fn>\\S+)",
                "@<|/lib/python\\d[^/]*/(?!(?:site|dist)-packages/)", "(?:site|dist)-packages/|\\.pyx$", null, true),
        GO("(?m)^(?<fn>\\S+)\\([^()\\r\\n]*\\)\\R\\h+(?<file>\\S+\\.go):(?<line>\\d+)",
                "^(?:runtime[./]|panic@|internal/)|/usr/local/go/src/|/go/src/(?:runtime|internal)/",
                "/pkg/mod/|/vendor/|^(?:golang\\.org|gopkg\\.in|google\\.golang\\.org|go\\.opentelemetry\\.io|gorm\\.io)/"
                        + "|^github\\.com/(?:gin-gonic|labstack/echo|gofiber/fiber|go-chi/chi|gorilla|jackc/pgx|lib/pq"
                        + "|go-sql-driver|redis/go-redis|grpc-ecosystem)/", "(?m)^panic\\(", false),
        RUBY("(?<file>(?:[\\w-]+ \\([\\w.]+\\) )?[^\\s\"'\\[\\]:]+\\.rb):(?<line>\\d+):in [`'](?<fn>[^'`\\n]+)'",
                "@<internal:|/lib/ruby/\\d[^/]*/(?!gems/)", "\\) |/gems/", null, false),
        ELIXIR("(?m)^\\h*\\([a-z][\\w-]*\\s+[\\w.+-]+\\)\\s+(?<file>[^\\s:]+\\.exs?):(?<line>\\d+):\\s+(?<fn>[^\\r\\n(]+)",
                "^:|^(?:Enum|Kernel|List|Map|String|Stream|Task|GenServer|Agent|Process|Module|Code|IO|File|Application|Supervisor|Access|Keyword|MapSet|Tuple|Regex|Date|Time|DateTime|NaiveDateTime|URI|System)\\.",
                "^(?:Phoenix|Plug|Ecto|Bandit|Cowboy|Telemetry|Jason|Poison|Absinthe|Oban|Finch|Mint|Req|Tesla|Broadway|Swoosh|Gettext"
                        + "|Ash|LiveView|Postgrex|MyXQL|DBConnection|Redix|Hackney|HTTPoison|NimbleParsec)\\.",
                null, false),
        PHP("#\\d+\\s+(?<file>[^\\s(]+\\.php)\\((?<line>\\d+)\\):\\s+(?<fn>[^\\s(]+)\\(", null, "/vendor/", null, false);

        private final Pattern frame;
        private final Pattern runtime;
        private final Pattern library;
        private final Pattern crashSectionStart;
        private final boolean innermostLast;

        FrameSyntax(String frame, String runtime, String library, String crashSectionStart, boolean innermostLast) {
            this.frame = Pattern.compile(frame);
            this.runtime = runtime == null ? NEVER : Pattern.compile(runtime);
            this.library = Pattern.compile(library);
            this.crashSectionStart = crashSectionStart == null ? NEVER : Pattern.compile(crashSectionStart);
            this.innermostLast = innermostLast;
        }

        Optional<StackTrace> trace(String text) {
            List<MatchResult> matches = frame.matcher(text).results().toList();
            if (matches.isEmpty()) {
                return Optional.empty();
            }
            // Rust puts the reason between the panic header and the optional numbered backtrace.
            MatchResult first = matches.getFirst();
            int end = this == RUST && first.group("fn") == null ? first.end() : matches.getLast().end();
            String site = crashSite(crashSection(text, matches)).map(Frame::render).orElse("");
            return Optional.of(new StackTrace(first.start(), end, site, this == RUST ? first.group("reason") : null));
        }

        /**
         * The frames after the last section start (Java {@code Caused by:}, Go {@code panic(}) when there is one:
         * frames before it belong to the wrapping exception or to the recovery handler.
         */
        private List<Frame> crashSection(String text, List<MatchResult> matches) {
            int sectionStart = crashSectionStart.matcher(text).results().map(MatchResult::start).reduce((_, last) -> last).orElse(0);
            List<MatchResult> section = matches.stream().filter(match -> match.start() >= sectionStart).toList();
            List<Frame> frames = (section.isEmpty() ? matches : section).stream().map(this::toFrame).toList();
            return innermostLast ? frames.reversed() : frames;
        }

        private static Optional<Frame> crashSite(List<Frame> innermostFirst) {
            return innermostFirst.stream().filter(frame -> frame.origin() == Origin.APPLICATION).findFirst()
                    .or(() -> innermostFirst.stream().filter(frame -> frame.origin() == Origin.LIBRARY).findFirst());
        }

        private Frame toFrame(MatchResult match) {
            String function = StringUtils.defaultString(match.group("fn")).stripTrailing();
            String file = normalizeFile(StringUtils.defaultString(match.group("file")));
            return new Frame(function, file, StringUtils.defaultString(match.group("line")), origin(function + "@" + file));
        }

        private String normalizeFile(String file) {
            if (this != NODE) {
                return file;
            }
            return BUNDLE_HASH_CANDIDATE.matcher(file).replaceAll(match -> isBundleHash(file, match)
                    ? Matcher.quoteReplacement(match.group(1) + "HASH")
                    : Matcher.quoteReplacement(match.group()));
        }

        private static boolean isBundleHash(String file, MatchResult match) {
            return match.group(2).chars().anyMatch(Character::isDigit)
                    && isBundleSuffix(file.substring(match.end()));
        }

        private static boolean isBundleSuffix(String suffix) {
            Matcher extension = JS_EXTENSION.matcher(suffix);
            if (!extension.find()) {
                return false;
            }
            String qualifiers = suffix.substring(0, extension.start());
            if (qualifiers.isEmpty()) {
                return true;
            }
            if (!qualifiers.startsWith(".")) {
                return false;
            }
            return Arrays.stream(qualifiers.substring(1).split("\\.", -1))
                    .allMatch(BUNDLE_QUALIFIERS::contains);
        }

        private Origin origin(String location) {
            if (runtime.matcher(location).find()) {
                return Origin.RUNTIME;
            }
            return library.matcher(location).find() || FingerprintingContext.current().isLibraryFrame(location)
                    ? Origin.LIBRARY : Origin.APPLICATION;
        }
    }
}
