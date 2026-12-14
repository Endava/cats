package com.endava.cats.fuzzer.rules;

import com.endava.cats.exception.CatsUsageException;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleSeverity;
import com.endava.cats.fuzzer.rules.LintRuleDocument.RuleTarget;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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

        Assertions.assertThatThrownBy(() -> LintRuleParser.parseFiles(List.of(a.toFile())))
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

        Assertions.assertThatThrownBy(() -> LintRuleParser.parseFiles(List.of(tempDir.resolve("missing.yml").toFile())))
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
}
