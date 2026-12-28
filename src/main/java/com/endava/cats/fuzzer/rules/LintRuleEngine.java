package com.endava.cats.fuzzer.rules;

import com.endava.cats.fuzzer.api.Fuzzer;
import com.endava.cats.fuzzer.portfolio.api.LoadedContract;
import com.endava.cats.fuzzer.portfolio.api.PortfolioContext;
import com.endava.cats.fuzzer.portfolio.base.PortfolioDriftFormatter;
import com.endava.cats.fuzzer.rules.LintRuleDocument.LintRule;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleExpectation;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleSeverity;
import com.endava.cats.fuzzer.rules.OpenApiNodeProjector.ProjectedNode;
import com.endava.cats.fuzzer.special.FieldCorrelationEvaluator;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.CatsRequest;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.report.TestCaseListener;
import com.endava.cats.util.JsonUtils;
import com.google.gson.JsonObject;
import io.swagger.v3.oas.models.OpenAPI;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.commons.lang3.StringUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Singleton
public class LintRuleEngine {
    /** Starts the name of the fuzzer in the results of each custom rule. */
    public static final String CUSTOM_RULE_PREFIX = "CustomRule:";
    private static final String N_A = "N/A";
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{([^}]+)}");
    private static final Pattern AND_SPLITTER = Pattern.compile("&&");

    private final PrettyLogger log = PrettyLoggerFactory.getLogger(LintRuleEngine.class);
    private final TestCaseListener testCaseListener;

    @Inject
    public LintRuleEngine(TestCaseListener testCaseListener) {
        this.testCaseListener = testCaseListener;
    }

    public void executeForSingleContract(String contractName, OpenAPI openAPI, LintRuleDocument document) {
        if (openAPI == null || document == null) {
            return;
        }
        String name = StringUtils.defaultIfBlank(contractName, "contract");
        LoadedContract contract = new LoadedContract(name, Path.of(name), openAPI,
                Objects.toString(openAPI.getOpenapi(), "3.0"));
        executeRules(List.of(contract), document, false);
    }

    public void executeForPortfolio(PortfolioContext portfolio, LintRuleDocument document) {
        if (portfolio == null || document == null) {
            return;
        }
        executeRules(portfolio.contracts(), document, true);
    }

    private void executeRules(List<LoadedContract> contracts, LintRuleDocument document, boolean multiContractMode) {
        EvaluationContext ctx = new EvaluationContext(contracts, document.variables(), multiContractMode);
        for (LintRule rule : document.activeRules()) {
            testCaseListener.beforeFuzz(CUSTOM_RULE_PREFIX + rule.name(), N_A, N_A);
            try {
                FuzzingData data = FuzzingData.builder().path(N_A).contractPath(N_A).build();
                testCaseListener.createAndExecuteTest(log, ruleFuzzerAdapter(rule),
                        () -> runSingleRule(rule, ctx, data), data);
            } finally {
                testCaseListener.afterFuzz(N_A);
            }
        }
    }

    private void runSingleRule(LintRule rule, EvaluationContext ctx, FuzzingData data) {
        addDefaultTestMetadata(rule);
        if (ctx.contracts().size() < 2 && rule.isCrossContractOnly()) {
            testCaseListener.skipTest(log, "Cross-contract rule '%s' requires --portfolio with at least 2 contracts".formatted(rule.name()));
            return;
        }
        List<String> findings = evaluateRule(rule, ctx);
        reportFindings(rule, data, findings);
    }

    private void addDefaultTestMetadata(LintRule rule) {
        testCaseListener.addServer(N_A);
        testCaseListener.addPath(N_A);
        testCaseListener.addContractPath(N_A);
        testCaseListener.addFullRequestPath(N_A);
        CatsRequest request = CatsRequest.empty();
        request.setHttpMethod(N_A);
        testCaseListener.addRequest(request);
        testCaseListener.addScenario(log, "Evaluate custom lint rule '{}' on {}", rule.name(), rule.on().name().toLowerCase(Locale.ROOT));
        testCaseListener.addExpectedResult(log, rule.effectiveDescription());
    }

    private void reportFindings(LintRule rule, FuzzingData data, List<String> findings) {
        if (findings.isEmpty()) {
            testCaseListener.reportResultInfo(log, data, "Custom rule '{}' passed", rule.name());
            return;
        }
        String joined = String.join("\n", findings);
        if (rule.severity() == RuleSeverity.ERROR) {
            testCaseListener.reportResultError(log, data, rule.effectiveDescription(), "{}", joined);
        } else {
            testCaseListener.reportResultWarn(log, data, rule.effectiveDescription(), "{}", joined);
        }
    }

    static List<String> evaluateRule(LintRule rule, EvaluationContext ctx) {
        RuleExpectation expect = rule.expect();
        List<String> findings = new ArrayList<>();
        Map<String, List<ProjectedNode>> matchedByContract = collectMatchedNodes(rule, ctx);

        if (!expect.that().isEmpty()) {
            evaluateThat(expect.that(), matchedByContract, ctx, findings);
        }
        if (expect.forbid()) {
            evaluateForbid(matchedByContract, ctx.multiContractMode(), findings);
        }
        if (expect.require()) {
            evaluateRequire(rule, matchedByContract, ctx, findings);
        }
        if (ctx.contracts().size() >= 2 && StringUtils.isNotBlank(expect.consistent())) {
            evaluateConsistent(rule.name(), expect.consistent(), matchedByContract, findings);
        }
        if (ctx.contracts().size() >= 2 && StringUtils.isNotBlank(expect.unique())) {
            evaluateUnique(rule.name(), expect.unique(), matchedByContract, findings);
        }
        return findings;
    }

    private static Map<String, List<ProjectedNode>> collectMatchedNodes(LintRule rule, EvaluationContext ctx) {
        Map<String, List<ProjectedNode>> result = new LinkedHashMap<>();
        for (LoadedContract contract : ctx.contracts()) {
            List<ProjectedNode> matched = OpenApiNodeProjector.project(contract, rule.on()).stream()
                    .filter(node -> matchesPredicate(rule.when(), node.json(), ctx.variables()))
                    .toList();
            result.put(contract.name(), matched);
        }
        return result;
    }

    private static void evaluateThat(List<String> expressions, Map<String, List<ProjectedNode>> matchedByContract,
                                     EvaluationContext ctx, List<String> findings) {
        matchedByContract.forEach((_, nodes) -> {
            for (ProjectedNode node : nodes) {
                for (String expr : expressions) {
                    if (!matchesPredicate(expr, node.json(), ctx.variables())) {
                        findings.add("%s failed [%s]".formatted(formatNodeRef(node, ctx.multiContractMode()), expr));
                    }
                }
            }
        });
    }

    private static void evaluateForbid(Map<String, List<ProjectedNode>> matchedByContract,
                                       boolean multiContractMode, List<String> findings) {
        matchedByContract.forEach((_, nodes) -> {
            for (ProjectedNode node : nodes) {
                findings.add("Forbidden match at %s".formatted(formatNodeRef(node, multiContractMode)));
            }
        });
    }

    private static void evaluateRequire(LintRule rule, Map<String, List<ProjectedNode>> matchedByContract,
                                        EvaluationContext ctx, List<String> findings) {
        for (LoadedContract contract : ctx.contracts()) {
            if (!contractMatchesContractGuard(rule.when(), contract, ctx.variables())) {
                continue;
            }
            List<ProjectedNode> matched = matchedByContract.getOrDefault(contract.name(), List.of());
            if (matched.isEmpty()) {
                String prefix = ctx.multiContractMode() ? "[%s] ".formatted(contract.name()) : "";
                findings.add("%sNo %s matched required condition [%s]".formatted(
                        prefix, rule.on().name().toLowerCase(Locale.ROOT), StringUtils.defaultIfBlank(rule.when(), "*")));
            }
        }
    }

    private static boolean contractMatchesContractGuard(String whenExpr, LoadedContract contract, Map<String, String> variables) {
        if (StringUtils.isBlank(whenExpr) || !whenExpr.contains("contract.")) {
            return true;
        }
        List<String> contractClauses = extractTopLevelContractClauses(whenExpr);
        if (contractClauses.isEmpty()) {
            return true;
        }
        JsonObject wrapper = new JsonObject();
        wrapper.add("contract", OpenApiNodeProjector.buildContractMeta(contract));
        String wrapperJson = JsonUtils.GSON_NO_PRETTY_PRINTING.toJson(wrapper);
        for (String clause : contractClauses) {
            if (!matchesPredicate(clause, wrapperJson, variables)) {
                return false;
            }
        }
        return true;
    }

    private static List<String> extractTopLevelContractClauses(String whenExpr) {
        if (whenExpr.contains("||")) {
            return List.of();
        }
        List<String> clauses = new ArrayList<>();
        for (String part : AND_SPLITTER.split(whenExpr, -1)) {
            String trimmed = stripOuterParens(part.trim());
            if (trimmed.startsWith("contract.")) {
                clauses.add(trimmed);
            }
        }
        return clauses;
    }

    private static String stripOuterParens(String expr) {
        String current = expr;
        while (current.startsWith("(") && current.endsWith(")") && current.length() > 2) {
            current = current.substring(1, current.length() - 1).trim();
        }
        return current;
    }

    record EvaluationContext(List<LoadedContract> contracts, Map<String, String> variables, boolean multiContractMode) {
    }

    private static void evaluateConsistent(String ruleName, String template,
                                           Map<String, List<ProjectedNode>> matchedByContract,
                                           List<String> findings) {
        Map<String, List<String>> variantToContracts = new LinkedHashMap<>();
        matchedByContract.forEach((contractName, nodes) -> {
            Set<String> distinctValues = new LinkedHashSet<>();
            for (ProjectedNode node : nodes) {
                String extracted = interpolateNodeTemplate(template, node.json());
                if (StringUtils.isNotBlank(extracted)) {
                    distinctValues.add(extracted);
                }
            }
            for (String val : distinctValues) {
                variantToContracts.computeIfAbsent(val, _ -> new ArrayList<>()).add(contractName);
            }
        });
        long distinctContracts = variantToContracts.values().stream().flatMap(List::stream).distinct().count();
        if (distinctContracts >= 2) {
            PortfolioDriftFormatter.formatDrift(ruleName, variantToContracts).ifPresent(findings::add);
        }
    }

    private static void evaluateUnique(String ruleName, String template,
                                       Map<String, List<ProjectedNode>> matchedByContract,
                                       List<String> findings) {
        Map<String, Set<String>> valueToContracts = new TreeMap<>();
        matchedByContract.forEach((contractName, nodes) -> {
            for (ProjectedNode node : nodes) {
                String extracted = interpolateNodeTemplate(template, node.json());
                if (StringUtils.isNotBlank(extracted)) {
                    valueToContracts.computeIfAbsent(extracted, _ -> new TreeSet<>()).add(contractName);
                }
            }
        });
        valueToContracts.forEach((value, contracts) -> {
            if (contracts.size() >= 2) {
                findings.add("Rule '%s': duplicate value '%s' across %d contracts %s"
                        .formatted(ruleName, value, contracts.size(),
                                PortfolioDriftFormatter.formatContractList(new ArrayList<>(contracts))));
            }
        });
    }

    static String interpolateNodeTemplate(String template, String nodeJson) {
        if (StringUtils.isBlank(template)) {
            return null;
        }
        String trimmed = template.trim();
        if (!trimmed.contains("${")) {
            return lookupScalar(nodeJson, trimmed);
        }
        Matcher matcher = PLACEHOLDER.matcher(trimmed);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String value = lookupScalar(nodeJson, matcher.group(1).trim());
            if (value == null) {
                return null;
            }
            matcher.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    private static String lookupScalar(String nodeJson, String fieldPath) {
        Object val = FieldCorrelationEvaluator.lookupJsonPath(nodeJson, fieldPath);
        if (val == null || JsonUtils.isNotSet(String.valueOf(val))) {
            return null;
        }
        String str = String.valueOf(val).trim();
        return str.isEmpty() || "null".equalsIgnoreCase(str) ? null : str;
    }

    private static boolean matchesPredicate(String expr, String nodeJson, Map<String, String> variables) {
        if (StringUtils.isBlank(expr)) {
            return true;
        }
        return FieldCorrelationEvaluator.evaluateBooleanExpression(expr, nodeJson, null, null, variables);
    }

    private static String formatNodeRef(ProjectedNode node, boolean multiContractMode) {
        return multiContractMode
                ? "[%s] %s".formatted(node.contractName(), node.location())
                : node.location();
    }

    private static Fuzzer ruleFuzzerAdapter(LintRule rule) {
        return new Fuzzer() {
            @Override
            public void fuzz(FuzzingData data) {
                // executed via LintRuleEngine
            }

            @Override
            public String description() {
                return rule.effectiveDescription();
            }

            @Override
            public String toString() {
                return CUSTOM_RULE_PREFIX + rule.name();
            }
        };
    }
}
