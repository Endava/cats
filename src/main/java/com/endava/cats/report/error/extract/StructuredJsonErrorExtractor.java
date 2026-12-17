package com.endava.cats.report.error.extract;

import com.endava.cats.config.FingerprintingContext;
import com.endava.cats.report.error.contract.ErrorResponseContract;
import com.endava.cats.report.error.fields.ErrorEnvelope;
import com.endava.cats.report.error.fields.ErrorFieldReader;
import com.endava.cats.report.error.fields.ErrorFieldRoleResolver;
import com.endava.cats.report.error.fields.ErrorFieldRoles;
import com.endava.cats.report.error.fields.ErrorTypeFields;
import com.endava.cats.report.error.fields.JsonErrorFields;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.apache.commons.lang3.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Extracts the root cause of JSON error bodies. Besides the usual {@code error}/{@code message} fields it reads the
 * structured messages of the common frameworks:
 * <ul>
 *     <li>string arrays: NestJS {@code message: [...]}, Spring {@code messages: [...]};</li>
 *     <li>arrays of objects with a message and a location: FastAPI {@code detail: [{loc, msg}]}, RFC 9457
 *     {@code errors: [{pointer, detail}]}, Spring {@code errors: [{field, defaultMessage}]}, express-validator;</li>
 *     <li>maps of field to messages: ASP.NET, Laravel and Rails {@code errors: {field: [...]}}, and Django REST
 *     framework or Rails scaffolds when the whole body is such a map.</li>
 * </ul>
 * Custom envelopes are read by field role ({@link ErrorFieldReader}): the roles come from the contract when the body
 * matches the error schema it declares for the response ({@link ErrorResponseContract}), from the field names
 * otherwise. Bodies cut in the middle of the JSON (report summaries keep 1000 characters) are recovered from the
 * string fields that survived, read by field name.
 */
public final class StructuredJsonErrorExtractor implements ErrorBodyExtractor {
    private static final List<String> STACK_KEYS = Stream.concat(JsonErrorFields.STACK_KEYS.stream(),
            Stream.of("traces", "backtrace", "stack_trace")).toList();
    private static final List<String> TRACE_ENTRY_KEYS = List.of("trace", "frame");
    private static final List<String> FRAME_FILE_KEYS = List.of("file", "fileName", "filename", "path", "source");
    private static final List<String> FRAME_LINE_KEYS = List.of("line", "lineNumber", "lineno", "lineNo");
    private static final List<String> FRAME_CLASS_KEYS = List.of("class", "className", "module");
    private static final List<String> FRAME_FUNCTION_KEYS = List.of("function", "methodName", "method", "name");
    private static final List<String> TRUNCATED_DETAIL_KEYS = List.of("detail", "message", "description", "error_description",
            "reason", "msg", "errorMessage", "error_message");
    private static final Pattern RUBY_INSPECT = Pattern.compile("(?s)#<([\\w:]+):\\s*(.*)>");
    private static final Pattern PHP_CLOSURE = Pattern.compile("\\{closure[^}]*}");

    private final ErrorResponseContract contract;

    StructuredJsonErrorExtractor() {
        this(ErrorResponseContract.NONE);
    }

    StructuredJsonErrorExtractor(ErrorResponseContract contract) {
        this.contract = contract;
    }

    @Override
    public Optional<ErrorCause> extract(String body) {
        String trimmed = body.strip();
        if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
            return Optional.empty();
        }
        if (!JsonUtils.isValidJson(trimmed)) {
            return truncated(trimmed);
        }
        try {
            return fromRoot(JsonUtils.parseAsJsonElement(trimmed));
        } catch (RuntimeException _) {
            return Optional.empty();
        }
    }

    private Optional<ErrorCause> fromRoot(JsonElement root) {
        if (root.isJsonObject()) {
            return Optional.of(fromObject(root.getAsJsonObject())).filter(cause -> !cause.isEmpty());
        }
        List<JsonElement> items = root.isJsonArray() ? root.getAsJsonArray().asList() : List.of();
        if (!items.isEmpty() && items.getFirst().isJsonObject()) {
            return fromRoot(items.getFirst());
        }
        boolean messageArray = !items.isEmpty() && items.stream().allMatch(JsonElement::isJsonPrimitive);
        return messageArray ? Optional.of(new ErrorCause("", nameReader().arrayMessages(root.getAsJsonArray()), "")) : Optional.empty();
    }

    private ErrorCause fromObject(JsonObject root) {
        ErrorFieldRoles roles = contract.rolesFor(root).withIgnoredFields(FingerprintingContext.current()::isIgnoredField);
        ErrorFieldReader reader = new ErrorFieldReader(roles);
        JsonObject obj = ErrorEnvelope.unwrap(root);
        String stack = stackText(obj);
        List<String> messages = ErrorFieldReader.firstNonEmpty(() -> reader.messages(obj), () -> traceMessage(stack));
        String frame = StackFrameParser.crashSite(stack.isEmpty() ? String.join("\n", messages) : stack);
        ErrorCause cause = withRubyInspectionSplit(causeWithType(root, reader.type(obj), messages, frame, roles));
        return cause.isEmpty() ? new ErrorCause("", List.of(reader.leaves(obj)), frame) : cause;
    }

    /**
     * Bodies without a code or type field keep the type of the first nested code, type, message or detail of the
     * error object (Google-style {@code {"error": {"message": "Invalid channel."}}}): the message then partitions the
     * templates and is not repeated as a message.
     */
    private static ErrorCause causeWithType(JsonObject root, ErrorTypeFields.ErrorType type, List<String> messages, String frame,
                                            ErrorFieldRoles roles) {
        if (!type.value().isEmpty()) {
            return causeOf(type, messages, frame);
        }
        String nestedType = JsonErrorFields.errorType(root, roles);
        List<String> others = messages.stream().filter(message -> !message.strip().equalsIgnoreCase(nestedType)).toList();
        return new ErrorCause(nestedType, others, frame);
    }

    private static ErrorCause causeOf(ErrorTypeFields.ErrorType type, List<String> messages, String frame) {
        return new ErrorCause(type, messages, frame);
    }

    private static ErrorFieldReader nameReader() {
        return new ErrorFieldReader(ErrorFieldRoleResolver.BY_NAME.withIgnoredFields(FingerprintingContext.current()::isIgnoredField));
    }

    /**
     * Without any message field, the exception line of the trace is the message, e.g. Spring's
     * {@code "trace": "java.lang.NullPointerException: Cannot invoke ...\n\tat ..."}.
     */
    private static List<String> traceMessage(String stack) {
        return StackFrameParser.parse(stack).map(trace -> trace.message(stack)).filter(StringUtils::isNotBlank)
                .map(List::of).orElse(List.of());
    }

    /**
     * Rails reports the exception as {@code #<KeyError: key not found: :owner>}: the class is the error type and the
     * rest is the message when the body has no other one.
     */
    private static ErrorCause withRubyInspectionSplit(ErrorCause cause) {
        Matcher inspection = RUBY_INSPECT.matcher(cause.errorType());
        if (!inspection.matches()) {
            return cause;
        }
        String detail = inspection.group(2);
        if (detail.length() >= 2 && detail.startsWith("\"") && detail.endsWith("\"")) {
            detail = TruncatedJsonFields.unescape(detail.substring(1, detail.length() - 1));
        }
        List<String> messages = cause.messages().isEmpty() ? List.of(detail) : cause.messages();
        return new ErrorCause(inspection.group(1), messages, cause.stackFrame());
    }

    private static String stackText(JsonObject obj) {
        return STACK_KEYS.stream().map(obj::get).filter(value -> value != null && !value.isJsonNull())
                .map(StructuredJsonErrorExtractor::traceText).filter(StringUtils::isNotBlank).findFirst().orElse("");
    }

    /**
     * Flattens a trace value into text: a string, an array of lines, Rails' {@code {"Application Trace": [{"trace": ...}]}}
     * or Laravel's {@code [{"file", "line", "function"}]}, which is rendered like a PHP trace.
     */
    private static String traceText(JsonElement trace) {
        if (trace.isJsonPrimitive()) {
            return trace.getAsString();
        }
        Stream<JsonElement> children = trace.isJsonArray() ? trace.getAsJsonArray().asList().stream()
                : trace.getAsJsonObject().asMap().values().stream();
        return children.map(StructuredJsonErrorExtractor::traceEntry).collect(Collectors.joining("\n"));
    }

    private static String traceEntry(JsonElement entry) {
        if (!entry.isJsonObject()) {
            return traceText(entry);
        }
        JsonObject frame = entry.getAsJsonObject();
        String line = ErrorFieldReader.firstPrimitive(frame, TRACE_ENTRY_KEYS);
        return line.isEmpty() ? structuredFrameLine(frame) : line;
    }

    private static String structuredFrameLine(JsonObject frame) {
        String file = ErrorFieldReader.firstPrimitive(frame, FRAME_FILE_KEYS);
        if (file.isEmpty()) {
            return "";
        }
        String ext = extensionOf(file);
        if (".php".equals(ext)) {
            return phpTraceLine(frame);
        }
        String line = ErrorFieldReader.firstPrimitive(frame, FRAME_LINE_KEYS);
        if (!StringUtils.isNumeric(line)) {
            return "";
        }
        String owner = ErrorFieldReader.firstPrimitive(frame, FRAME_CLASS_KEYS);
        String fn = ErrorFieldReader.firstPrimitive(frame, FRAME_FUNCTION_KEYS);
        return formatFrameByExtension(ext, new FrameLocation(owner, fn, file, line));
    }

    private static String formatFrameByExtension(String ext, FrameLocation loc) {
        return switch (ext) {
            case ".java", ".kt", ".kts", ".scala", ".groovy", ".clj" -> jvmTraceLine(loc);
            case ".py", ".pyx" -> "File \"%s\", line %s, in %s".formatted(loc.file(), loc.line(), joinCallee(".", loc.owner(), loc.function()));
            case ".js", ".mjs", ".cjs", ".ts", ".tsx", ".jsx" -> nodeTraceLine(joinCallee(".", loc.owner(), loc.function()), loc.file(), loc.line());
            case ".go" -> "%s()\n\t%s:%s".formatted(joinCallee(".", loc.owner(), loc.function()), loc.file(), loc.line());
            case ".rb" -> "%s:%s:in '%s'".formatted(loc.file(), loc.line(), joinCallee("#", loc.owner(), loc.function()));
            case ".rs" -> "0: %s\n    at %s:%s".formatted(joinCallee("::", loc.owner(), loc.function()), loc.file(), loc.line());
            case ".cs", ".fs", ".vb" -> "at %s() in %s:line %s".formatted(joinCallee(".", loc.owner(), loc.function()), loc.file(), loc.line());
            case ".ex", ".exs" -> "(app 0.0.0) %s:%s: %s".formatted(loc.file(), loc.line(), joinCallee(".", loc.owner(), loc.function()));
            default -> "";
        };
    }

    private static String jvmTraceLine(FrameLocation loc) {
        String callee = joinCallee(".", loc.owner(), loc.function());
        if (!callee.contains(".")) {
            return "";
        }
        int slash = Math.max(loc.file().lastIndexOf('/'), loc.file().lastIndexOf('\\'));
        String baseFile = slash >= 0 ? loc.file().substring(slash + 1) : loc.file();
        return "at %s(%s:%s)".formatted(callee, baseFile, loc.line());
    }

    private record FrameLocation(String owner, String function, String file, String line) {
    }

    private static String nodeTraceLine(String callee, String file, String line) {
        return callee.isEmpty() ? "at %s:%s:0".formatted(file, line) : "at %s (%s:%s:0)".formatted(callee, file, line);
    }

    private static String joinCallee(String separator, String owner, String fn) {
        return Stream.of(owner, fn).filter(StringUtils::isNotBlank).collect(Collectors.joining(separator));
    }

    private static String extensionOf(String file) {
        String lower = file.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        return dot > Math.max(lower.lastIndexOf('/'), lower.lastIndexOf('\\')) ? lower.substring(dot) : "";
    }

    private static String phpTraceLine(JsonObject frame) {
        String callee = Stream.of("class", "function").map(key -> ErrorFieldReader.firstPrimitive(frame, List.of(key)))
                .filter(StringUtils::isNotBlank).map(name -> PHP_CLOSURE.matcher(name).replaceAll("{closure}"))
                .collect(Collectors.joining("::"));
        return "#0 %s(%s): %s()".formatted(ErrorFieldReader.firstPrimitive(frame, FRAME_FILE_KEYS),
                ErrorFieldReader.firstPrimitive(frame, FRAME_LINE_KEYS), callee);
    }

    /**
     * Report summaries keep only the first 1000 characters of a body, which often cuts a JSON error object in half.
     * The error type and the first detail are recovered from the string fields that survived, at any depth and by
     * field name: a cut body is neither matched against the contract nor read by field role.
     */
    private static Optional<ErrorCause> truncated(String trimmed) {
        if (!trimmed.startsWith("{")) {
            return Optional.empty();
        }
        var validation = TruncatedJsonFields.validation(trimmed, ErrorFieldReader.MAX_MESSAGES);
        var reader = nameReader();
        List<String> items = reader.arrayMessages(validation.items());
        if (!items.isEmpty()) {
            String trace = StringUtils.defaultIfBlank(stackText(validation.fields()), TruncatedJsonFields.trace(trimmed));
            String frame = StackFrameParser.crashSite(StringUtils.defaultIfBlank(trace, String.join("\n", items)));
            return Optional.of(new ErrorCause(reader.type(validation.fields()), items, frame));
        }
        Map<String, String> fields = new LinkedHashMap<>();
        TruncatedJsonFields.recover(trimmed).forEach((key, value) -> {
            if (!FingerprintingContext.current().isIgnoredField(key)) {
                fields.put(key, value);
            }
        });
        // Trace recovery returns a captured string (possibly empty), or an empty string when absent.
        String stack = Objects.requireNonNull(TruncatedJsonFields.trace(trimmed));
        String detail = firstPresent(fields, TRUNCATED_DETAIL_KEYS);
        List<String> messages = detail.isEmpty() ? traceMessage(stack) : List.of(detail);
        String frame = StackFrameParser.crashSite(stack.isEmpty() ? TruncatedJsonFields.unescape(trimmed) : stack);
        ErrorCause cause = withRubyInspectionSplit(causeOf(truncatedType(fields), messages, frame));
        return Optional.of(cause).filter(found -> !found.isEmpty());
    }

    private static ErrorTypeFields.ErrorType truncatedType(Map<String, String> fields) {
        JsonObject recovered = new JsonObject();
        fields.forEach(recovered::addProperty);
        return ErrorTypeFields.choose(recovered, field -> Optional.empty());
    }

    private static String firstPresent(Map<String, String> fields, List<String> keys) {
        return keys.stream().map(fields::get).filter(Objects::nonNull).filter(StringUtils::isNotBlank).findFirst().orElse("");
    }
}
