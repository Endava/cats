package com.endava.cats.fuzzer.rules;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.fuzzer.rules.LintRuleDocument.LintRule;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleExpectation;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleSeverity;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleTarget;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

@QuarkusTest
class LintRuleParserTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldParseVariablesImportsTagsAndInterpolateKnownVarsOnly() throws IOException {
        Path base = tempDir.resolve("base-rules.yml");
        Path child = tempDir.resolve("org-rules.yml");

        Files.writeString(base, """
                variables:
                  gatewayHost: "api\\\\.acme\\\\.com"
                rules:
                  - name: "publicGatewayHost"
                    description: "Public APIs must use gateway"
                    tags: [security, gateway]
                    severity: error
                    on: server
                    when: "contract.x-audience == 'public'"
                    expect:
                      that:
                        - "url matches '^https://${gatewayHost}/.*'"
                """, StandardCharsets.UTF_8);

        Files.writeString(child, """
                imports:
                  - "base-rules.yml"
                ruleTags: [security, portfolio]
                skipRuleTags: [experimental]
                rules:
                  - name: "consistentTenantHeader"
                    tags: [portfolio]
                    on: parameter
                    if: "in == 'header' && name matches '(?i).*tenant.*'"
                    expect:
                      consistent: "${name} (${type})"
                  - name: "ignoredExperimental"
                    tags: [portfolio, experimental]
                    on: operation
                    expect:
                      forbid: true
                """, StandardCharsets.UTF_8);

        LintRuleDocument doc = LintRuleParser.parseFiles(List.of(child.toFile()));

        Assertions.assertThat(doc.rules()).hasSize(3);
        Assertions.assertThat(doc.activeRules())
                .hasSize(2)
                .extracting(LintRuleDocument.LintRule::name)
                .containsExactly("publicGatewayHost", "consistentTenantHeader");
        Assertions.assertThat(doc.activeRules().getFirst().severity()).isEqualTo(RuleSeverity.ERROR);
        Assertions.assertThat(doc.activeRules().getFirst().on()).isEqualTo(RuleTarget.SERVER);
        Assertions.assertThat(doc.activeRules().getFirst().expect().that())
                .containsExactly("url matches '^https://api\\.acme\\.com/.*'");
        Assertions.assertThat(doc.activeRules().get(1).expect().consistent()).isEqualTo("${name} (${type})");
    }

    @Test
    void shouldRejectInvalidRuleDefinitionsAndCyclicImports() throws IOException {
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - on: operation\n    expect:\n      forbid: true"))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("missing required 'name'");

        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - name: badTarget\n    on: bogus\n    expect:\n      forbid: true"))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("invalid 'on' target");

        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - name: badExpect\n    on: operation\n    expect: {}"))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("at least one expectation");

        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - name: conflict\n    on: operation\n    expect:\n      forbid: true\n      require: true"))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("cannot set both");

        Path a = tempDir.resolve("a.yml");
        Path b = tempDir.resolve("b.yml");
        Files.writeString(a, "imports:\n  - b.yml\nrules: []\n", StandardCharsets.UTF_8);
        Files.writeString(b, "imports:\n  - a.yml\nrules: []\n", StandardCharsets.UTF_8);

        List<File> cyclicFiles = List.of(a.toFile());
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseFiles(cyclicFiles))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("Cyclic import");
    }

    @Test
    void shouldAllowChildFileToOverrideImportedRuleByName() throws IOException {
        Path base = tempDir.resolve("corp.yml");
        Path team = tempDir.resolve("team.yml");
        Files.writeString(base, """
                rules:
                  - name: "noHttp"
                    severity: warn
                    on: server
                    expect:
                      that:
                        - "url not matches '^http://.*'"
                """, StandardCharsets.UTF_8);
        Files.writeString(team, """
                imports:
                  - "corp.yml"
                rules:
                  - name: "noHttp"
                    severity: error
                    on: server
                    expect:
                      that:
                        - "url not matches '^http://.*'"
                """, StandardCharsets.UTF_8);

        LintRuleDocument doc = LintRuleParser.parseFiles(List.of(team.toFile()));
        Assertions.assertThat(doc.activeRules()).hasSize(1);
        Assertions.assertThat(doc.activeRules().getFirst().severity()).isEqualTo(RuleSeverity.ERROR);
    }

    @Test
    void shouldHandleEmptyInputsDiamondImportsScalarListsAndAllValidationErrors() throws IOException {
        Assertions.assertThat(LintRuleParser.parseFiles(null).rules()).isEmpty();
        Assertions.assertThat(LintRuleParser.parseFiles(List.of()).rules()).isEmpty();

        List<File> missingFiles = List.of(tempDir.resolve("missing.yml").toFile());
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseFiles(missingFiles))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("does not exist");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("   "))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("empty");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("[\n  just-a-list\n]"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("root must be a mapping");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules: [:::"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("Unable to parse");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules: not-a-list"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("must be a list");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - scalar-rule"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("must be a YAML mapping");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - name: badSev\n    severity: fatal\n    on: contract\n    expect:\n      forbid: true"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("invalid severity");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - name: noExpect\n    on: contract"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("missing required 'expect'");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("imports:\n  - nonexistent-import.yml"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("Imported lint rules file does not exist");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("imports: 123\nrules: []\n"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("Invalid 'imports'");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - name: badWhenRegex\n    on: server\n    when: \"url matches '[unclosed'\"\n    expect:\n      forbid: true"))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("invalid regex");
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseContent("rules:\n  - name: badThatRegex\n    on: server\n    expect:\n      that:\n        - \"url not matches '(unclosed'\""))
                .isInstanceOf(CatsUsageException.class).hasMessageContaining("invalid regex");

        // Diamond import deduplication + scalar tags/that + target/severity aliases
        Path shared = tempDir.resolve("shared.yml");
        Path left = tempDir.resolve("left.yml");
        Path right = tempDir.resolve("right.yml");
        Path root = tempDir.resolve("root.yml");
        Files.writeString(shared, """
                rules:
                  - name: "sharedRule"
                    tags: core
                    severity: warning
                    target: contracts
                    expect:
                      that: "title is not null"
                """, StandardCharsets.UTF_8);
        Files.writeString(left, "imports: shared.yml\nrules: []\n", StandardCharsets.UTF_8);
        Files.writeString(right, "imports: [shared.yml]\nrules: []\n", StandardCharsets.UTF_8);
        Files.writeString(root, """
                imports: [left.yml, right.yml]
                ruleTags: [core]
                rules:
                  - name: "unmatchedTagRule"
                    tags: [other]
                    on: fields
                    expect:
                      forbid: true
                """, StandardCharsets.UTF_8);

        LintRuleDocument doc = LintRuleParser.parseFiles(List.of(root.toFile()));
        Assertions.assertThat(doc.activeRules()).hasSize(1);
        Assertions.assertThat(doc.activeRules().getFirst().effectiveDescription())
                .contains("sharedRule").contains("contract");

        Assertions.assertThat(RuleSeverity.fromString(null)).contains(RuleSeverity.WARN);
        Assertions.assertThat(RuleSeverity.fromString("unknown")).isEmpty();
        Assertions.assertThat(RuleTarget.fromString(null)).isEmpty();
        Assertions.assertThat(RuleTarget.fromString("servers")).contains(RuleTarget.SERVER);
        Assertions.assertThat(RuleTarget.fromString("operations")).contains(RuleTarget.OPERATION);
        Assertions.assertThat(RuleTarget.fromString("params")).contains(RuleTarget.PARAMETER);
        Assertions.assertThat(RuleTarget.fromString("responses")).contains(RuleTarget.RESPONSE);
        Assertions.assertThat(RuleTarget.fromString("schemas")).contains(RuleTarget.SCHEMA);
    }

    @Test
    void shouldCoverLintRuleDocumentDefaultsAndCrossContractCombinations() {
        LintRuleDocument emptyDoc = new LintRuleDocument(null, null, null, null);
        Assertions.assertThat(emptyDoc.variables()).isEmpty();
        Assertions.assertThat(emptyDoc.ruleTags()).isEmpty();
        Assertions.assertThat(emptyDoc.skipRuleTags()).isEmpty();
        Assertions.assertThat(emptyDoc.activeRules()).isEmpty();

        RuleExpectation emptyExp = new RuleExpectation(null, "  ", "  ", false, false);
        RuleExpectation uniqueOnly = new RuleExpectation(List.of(), "", "${id}", false, false);
        RuleExpectation consistentAndThat = new RuleExpectation(List.of("a == 'b'"), "${id}", null, false, false);
        RuleExpectation forbidOnly = new RuleExpectation(List.of(), null, null, true, false);
        RuleExpectation requireOnly = new RuleExpectation(List.of(), null, null, false, true);

        LintRule fallbackDescRule = new LintRule("r1", "  ", null, null, RuleTarget.SCHEMA, null, uniqueOnly);
        LintRule explicitDescRule = new LintRule("r2", "Explicit", List.of("a"), RuleSeverity.ERROR, RuleTarget.SERVER, null, consistentAndThat);

        Assertions.assertThat(emptyExp.isEmpty()).isTrue();
        Assertions.assertThat(uniqueOnly.isEmpty()).isFalse();
        Assertions.assertThat(forbidOnly.hasPerContractChecks()).isTrue();
        Assertions.assertThat(requireOnly.hasPerContractChecks()).isTrue();
        Assertions.assertThat(fallbackDescRule.severity()).isEqualTo(RuleSeverity.WARN);
        Assertions.assertThat(fallbackDescRule.isCrossContractOnly()).isTrue();
        Assertions.assertThat(fallbackDescRule.effectiveDescription()).contains("r1").contains("schema");
        Assertions.assertThat(explicitDescRule.isCrossContractOnly()).isFalse();
        Assertions.assertThat(explicitDescRule.effectiveDescription()).isEqualTo("Explicit");
        Assertions.assertThat(RuleSeverity.fromString("   ")).contains(RuleSeverity.WARN);
        Assertions.assertThat(RuleSeverity.fromString("fail")).contains(RuleSeverity.ERROR);
        Assertions.assertThat(RuleTarget.fromString("   ")).isEmpty();
    }

    @Test
    void shouldHandleBooleanStringsNullExpectationsAndParseErrors() {
        LintRuleDocument doc = LintRuleParser.parseContent("""
                variables:
                  key: 123
                  emptyVal:
                rules:
                  - name: "stringBoolForbid"
                    on: operation
                    expect:
                      forbid: "true"
                      unique: "${operationId}"
                  - name: "boolFalseRequire"
                    on: operation
                    expect:
                      require: "false"
                      that:
                        - "path == '/ok'"
                """);
        Assertions.assertThat(doc.activeRules()).hasSize(2);
        Assertions.assertThat(doc.activeRules().getFirst().expect().forbid()).isTrue();
        Assertions.assertThat(doc.activeRules().get(1).expect().require()).isFalse();

        Path dir = tempDir.resolve("as-dir");
        dir.toFile().mkdirs();
        List<File> dirFiles = List.of(dir.toFile());
        Assertions.assertThatThrownBy(() -> LintRuleParser.parseFiles(dirFiles))
                .isInstanceOf(CatsUsageException.class)
                .hasMessageContaining("does not exist");
    }
}
