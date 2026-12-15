package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.fuzzer.contract.util.SchemaReachabilityAnalyzer;
import com.endava.cats.fuzzer.contract.util.SchemaReachabilityAnalyzer.SchemaDirectionMap;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.handler.api.SchemaLocation;
import com.endava.cats.openapi.handler.api.SchemaWalker;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.CatsModelUtils;
import com.endava.cats.util.CatsUtil;
import com.endava.cats.util.OpenApiUtils;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Operation;
import io.swagger.v3.oas.models.PathItem;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.parameters.Parameter;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

@Linter
@Singleton
public class RegexSemanticsAndPortabilityLinter extends BaseLinter {
    private static final int MAX_BLANK_PROBE_LEN = 64;
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());

    public RegexSemanticsAndPortabilityLinter(TestCaseListener tcl) {
        super(tcl);
    }

    @Override
    @SuppressWarnings("rawtypes")
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check schema regex patterns for ECMA-262 portability, ReDoS risk, anchoring differentials, and required request string blank-input safety");
        testCaseListener.addExpectedResult(log, "Regex patterns should be ECMA-262 portable, ReDoS-safe, properly anchored, and required request strings should reject whitespace-only values");
        super.addDefaultsForPathAgnosticFuzzers();

        OpenAPI openAPI = data.getOpenApi();
        if (openAPI == null) {
            testCaseListener.skipTest(log, "OpenAPI specification not available");
            return;
        }

        Map<String, Schema> componentSchemas = OpenApiUtils.getComponentSchemas(openAPI);
        SchemaDirectionMap directions = SchemaReachabilityAnalyzer.analyze(openAPI);
        Set<String> violations = new LinkedHashSet<>();

        SchemaWalker.walk(openAPI, (loc, schema) -> inspectSchema(loc, schema, componentSchemas, directions, violations));
        inspectRequiredParameters(openAPI, componentSchemas, violations);

        if (violations.isEmpty()) {
            testCaseListener.reportResultInfo(log, data, "All regex patterns and required request strings satisfy portability and safety checks");
        } else {
            testCaseListener.reportResultWarn(log, data, "Regex portability or blank-string validation issues found", String.join("\n", violations));
        }
    }

    @SuppressWarnings("rawtypes")
    private static void inspectSchema(SchemaLocation loc, Schema<?> schema, Map<String, Schema> componentSchemas,
                                      SchemaDirectionMap directions, Set<String> violations) {
        if (schema == null) {
            return;
        }
        if (StringUtils.isNotBlank(schema.getPattern())) {
            inspectPattern(loc.fqn(), schema.getPattern(), violations);
        }
        if (directions.isRequestReachable(schema) && schema.getProperties() != null && CatsUtil.isNotEmpty(schema.getRequired())) {
            inspectRequiredProperties(loc.fqn(), schema, componentSchemas, violations);
        }
    }

    @SuppressWarnings("rawtypes")
    private static void inspectRequiredProperties(String ownerLocation, Schema<?> ownerSchema,
                                                  Map<String, Schema> componentSchemas, Set<String> violations) {
        Map<String, Schema> props = ownerSchema.getProperties();
        for (String reqProp : ownerSchema.getRequired()) {
            Schema<?> propSchema = CatsModelUtils.resolveSchema(props.get(reqProp), componentSchemas);
            if (isUnprotectedRequiredString(propSchema)) {
                checkBlankStringAcceptance(ownerLocation + "." + reqProp, propSchema, violations);
            }
        }
    }

    @SuppressWarnings("rawtypes")
    private static void inspectRequiredParameters(OpenAPI openAPI, Map<String, Schema> componentSchemas, Set<String> violations) {
        if (openAPI.getPaths() == null) {
            return;
        }
        openAPI.getPaths().forEach((path, pathItem) -> inspectPathParameters(path, pathItem, openAPI, componentSchemas, violations));
    }

    @SuppressWarnings("rawtypes")
    private static void inspectPathParameters(String path, PathItem pathItem, OpenAPI openAPI,
                                              Map<String, Schema> componentSchemas, Set<String> violations) {
        if (pathItem == null || pathItem.readOperationsMap() == null) {
            return;
        }
        pathItem.readOperationsMap().forEach((method, op) ->
                inspectOperationParameters(path, method.name(), pathItem, op, openAPI, componentSchemas, violations));
    }

    @SuppressWarnings("rawtypes")
    private static void inspectOperationParameters(String path, String method, PathItem pathItem, Operation op,
                                                   OpenAPI openAPI, Map<String, Schema> componentSchemas, Set<String> violations) {
        for (Parameter param : OpenApiUtils.collectPathAndOperationParameters(pathItem, op, openAPI)) {
            if (!Boolean.TRUE.equals(param.getRequired())) {
                continue;
            }
            Schema<?> resolved = CatsModelUtils.resolveSchema(param.getSchema(), componentSchemas);
            if (isUnprotectedRequiredString(resolved)) {
                String location = "Parameter '%s' (in: %s) of %s %s".formatted(param.getName(), param.getIn(), method, path);
                checkBlankStringAcceptance(location, resolved, violations);
            }
        }
    }

    private static boolean isUnprotectedRequiredString(Schema<?> schema) {
        if (schema == null || !CatsModelUtils.isStringSchema(schema) || Boolean.TRUE.equals(schema.getReadOnly())) {
            return false;
        }
        if (CatsUtil.isNotEmpty(schema.getEnum()) || schema.getConst() != null) {
            return false;
        }
        String format = schema.getFormat();
        return StringUtils.isBlank(format) || "password".equalsIgnoreCase(format);
    }

    private static void checkBlankStringAcceptance(String location, Schema<?> schema, Set<String> violations) {
        String label = location.startsWith("Parameter ") ? location : "'" + location + "'";
        String pattern = schema.getPattern();
        if (StringUtils.isBlank(pattern)) {
            violations.add("Required request string %s has no pattern rejecting whitespace-only values".formatted(label));
            return;
        }
        Pattern compiled = compileOrNull(pattern);
        if (compiled == null) {
            return;
        }
        int probeLen = schema.getMinLength() != null ? Math.clamp(schema.getMinLength(), 1, MAX_BLANK_PROBE_LEN) : 3;
        if (schema.getMaxLength() != null && schema.getMaxLength() >= 1) {
            probeLen = Math.min(probeLen, schema.getMaxLength());
        }
        String blankProbe = " ".repeat(probeLen);
        if (compiled.matcher(blankProbe).find()) {
            violations.add("Required request string %s pattern '%s' still accepts whitespace-only values".formatted(label, pattern));
        }
    }

    private static void inspectPattern(String location, String pattern, Set<String> violations) {
        if (compileOrNull(pattern) == null) {
            return;
        }
        if (hasNonEcma262Construct(pattern)) {
            violations.add("Schema '%s' pattern '%s' uses Java/PCRE-specific syntax not portable to default ECMA-262 regex".formatted(location, pattern));
        }
        if (hasNestedQuantifierReDoS(pattern)) {
            violations.add("Schema '%s' pattern '%s' contains nested quantifiers with potential ReDoS backtracking risk".formatted(location, pattern));
        }
        if (isUnanchoredPattern(pattern)) {
            violations.add("Schema '%s' pattern '%s' is unanchored (JSON Schema matches substrings while server validators like Java @Pattern anchor implicitly)".formatted(location, pattern));
        }
    }

    private static Pattern compileOrNull(String pattern) {
        try {
            return Pattern.compile(pattern);
        } catch (PatternSyntaxException _) {
            return null;
        }
    }

    static boolean hasNonEcma262Construct(String pattern) {
        boolean inCharClass = false;
        int i = 0;
        while (i < pattern.length()) {
            char c = pattern.charAt(i);
            if (c == '\\' && i + 1 < pattern.length()) {
                if (isNonEcmaEscape(pattern, i)) {
                    return true;
                }
                i += 2;
                continue;
            }
            if (c == '[') {
                inCharClass = true;
            } else if (c == ']') {
                inCharClass = false;
            } else if (!inCharClass && isNonEcmaAtom(pattern, i)) {
                return true;
            }
            i++;
        }
        return false;
    }

    private static boolean isNonEcmaAtom(String pattern, int idx) {
        return isInlineFlagOrAtomicGroup(pattern, idx) || isPossessiveQuantifier(pattern, idx);
    }

    private static boolean isNonEcmaEscape(String pattern, int slashIdx) {
        char next = pattern.charAt(slashIdx + 1);
        if (next == 'A' || next == 'z' || next == 'Z' || next == 'G') {
            return true;
        }
        return (next == 'p' || next == 'P') && slashIdx + 2 < pattern.length() && pattern.charAt(slashIdx + 2) == '{';
    }

    private static boolean isInlineFlagOrAtomicGroup(String pattern, int idx) {
        if (pattern.charAt(idx) != '(' || idx + 2 >= pattern.length() || pattern.charAt(idx + 1) != '?') {
            return false;
        }
        char third = pattern.charAt(idx + 2);
        return third == '>' || third == '-' || "imsuxdU".indexOf(third) >= 0;
    }

    private static boolean isPossessiveQuantifier(String pattern, int idx) {
        char c = pattern.charAt(idx);
        if ((c == '*' || c == '+' || c == '?' || c == '}') && idx + 1 < pattern.length()) {
            return pattern.charAt(idx + 1) == '+';
        }
        return false;
    }

    static boolean hasNestedQuantifierReDoS(String pattern) {
        Deque<Boolean> groupHasInnerQuantifier = new ArrayDeque<>();
        boolean inCharClass = false;
        boolean escaped = false;
        for (int i = 0; i < pattern.length(); i++) {
            char c = pattern.charAt(i);
            if (escaped) {
                escaped = false;
            } else if (c == '\\') {
                escaped = true;
            } else if (c == '[' || c == ']') {
                inCharClass = c == '[';
            } else if (!inCharClass && processReDoSChar(pattern, i, c, groupHasInnerQuantifier)) {
                return true;
            }
        }
        return false;
    }

    private static boolean processReDoSChar(String pattern, int idx, char c, Deque<Boolean> stack) {
        if (c == '(') {
            stack.push(false);
            return false;
        }
        if (c == ')' && !stack.isEmpty()) {
            boolean hadInner = stack.pop();
            boolean outerUnbounded = isUnboundedQuantifierAt(pattern, idx + 1);
            if (hadInner && outerUnbounded) {
                return true;
            }
            if (hadInner || outerUnbounded) {
                markTopGroupQuantified(stack);
            }
            return false;
        }
        if (isUnboundedQuantifierAt(pattern, idx)) {
            markTopGroupQuantified(stack);
        }
        return false;
    }

    private static void markTopGroupQuantified(Deque<Boolean> stack) {
        if (!stack.isEmpty()) {
            stack.pop();
            stack.push(true);
        }
    }

    private static boolean isUnboundedQuantifierAt(String pattern, int idx) {
        if (idx >= pattern.length()) {
            return false;
        }
        char c = pattern.charAt(idx);
        if (c == '*' || c == '+') {
            return true;
        }
        if (c == '{') {
            int close = pattern.indexOf('}', idx + 1);
            return close > idx + 1 && pattern.substring(idx + 1, close).endsWith(",");
        }
        return false;
    }

    static boolean isUnanchoredPattern(String pattern) {
        String trimmed = pattern.trim();
        if (trimmed.contains("\\S") || trimmed.contains("[^\\s")) {
            return false;
        }
        return !trimmed.startsWith("^") && !trimmed.endsWith("$");
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "regex-semantics-and-portability-linter";
    }

    @Override
    public String description() {
        return "checks regex patterns for ECMA-262 portability, ReDoS nested quantifiers, anchoring differentials, and required request string blank-input safety";
    }
}
