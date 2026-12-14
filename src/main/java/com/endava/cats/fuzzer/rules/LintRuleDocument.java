package com.endava.cats.fuzzer.rules;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

public record LintRuleDocument(
        Map<String, String> variables,
        List<String> ruleTags,
        List<String> skipRuleTags,
        List<LintRule> rules) {

    public LintRuleDocument {
        variables = variables == null ? Map.of() : Map.copyOf(variables);
        ruleTags = ruleTags == null ? List.of() : List.copyOf(ruleTags);
        skipRuleTags = skipRuleTags == null ? List.of() : List.copyOf(skipRuleTags);
        rules = rules == null ? List.of() : List.copyOf(rules);
    }

    public List<LintRule> activeRules() {
        return rules.stream()
                .filter(this::isRuleEnabledByTags)
                .toList();
    }

    private boolean isRuleEnabledByTags(LintRule rule) {
        List<String> lowerRuleTags = rule.tags().stream()
                .map(t -> t.toLowerCase(Locale.ROOT))
                .toList();
        if (!ruleTags.isEmpty() && lowerRuleTags.stream().noneMatch(ruleTags::contains)) {
            return false;
        }
        return skipRuleTags.isEmpty() || lowerRuleTags.stream().noneMatch(skipRuleTags::contains);
    }

    public record LintRule(
            String name,
            String description,
            List<String> tags,
            RuleSeverity severity,
            RuleTarget on,
            String when,
            RuleExpectation expect) {

        public LintRule {
            tags = tags == null ? List.of() : List.copyOf(tags);
            severity = severity == null ? RuleSeverity.WARN : severity;
        }

        public boolean isCrossContractOnly() {
            return expect.isCrossContract() && !expect.hasPerContractChecks();
        }

        public String effectiveDescription() {
            return description != null && !description.isBlank()
                    ? description
                    : "Custom lint rule '%s' on %s".formatted(name, on.name().toLowerCase(Locale.ROOT));
        }
    }

    public record RuleExpectation(
            List<String> that,
            String consistent,
            String unique,
            boolean forbid,
            boolean require) {

        public RuleExpectation {
            that = that == null ? List.of() : List.copyOf(that);
        }

        public boolean isEmpty() {
            return that.isEmpty()
                    && (consistent == null || consistent.isBlank())
                    && (unique == null || unique.isBlank())
                    && !forbid
                    && !require;
        }

        public boolean isCrossContract() {
            return (consistent != null && !consistent.isBlank()) || (unique != null && !unique.isBlank());
        }

        public boolean hasPerContractChecks() {
            return !that.isEmpty() || forbid || require;
        }
    }

    public enum RuleSeverity {
        WARN, ERROR;

        public static Optional<RuleSeverity> fromString(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.of(WARN);
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "warn", "warning" -> Optional.of(WARN);
                case "error", "err", "fail" -> Optional.of(ERROR);
                default -> Optional.empty();
            };
        }
    }

    public enum RuleTarget {
        CONTRACT, SERVER, OPERATION, PARAMETER, RESPONSE, SCHEMA, PROPERTY;

        public static Optional<RuleTarget> fromString(String raw) {
            if (raw == null || raw.isBlank()) {
                return Optional.empty();
            }
            return switch (raw.trim().toLowerCase(Locale.ROOT)) {
                case "contract", "contracts" -> Optional.of(CONTRACT);
                case "server", "servers" -> Optional.of(SERVER);
                case "operation", "operations" -> Optional.of(OPERATION);
                case "parameter", "parameters", "param", "params" -> Optional.of(PARAMETER);
                case "response", "responses" -> Optional.of(RESPONSE);
                case "schema", "schemas" -> Optional.of(SCHEMA);
                case "property", "properties", "field", "fields" -> Optional.of(PROPERTY);
                default -> Optional.empty();
            };
        }
    }
}
