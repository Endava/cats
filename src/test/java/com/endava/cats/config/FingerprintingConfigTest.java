package com.endava.cats.config;

import com.endava.cats.command.CatsExitCode;
import com.endava.cats.command.CompareCommand;
import com.endava.cats.command.model.ConfigOptions;
import com.endava.cats.model.CatsTestReport;
import com.endava.cats.model.ErrorSignature;
import com.endava.cats.model.Problem;
import com.endava.cats.model.ProblemKind;
import com.endava.cats.model.RequestVocabulary;
import com.endava.cats.report.error.extract.StackFrameParser;
import com.endava.cats.report.error.mask.ErrorSignatureMasker;
import com.endava.cats.report.error.mask.QuotedFragments;
import com.endava.cats.report.problem.OccurrenceKey;
import com.endava.cats.util.JsonUtils;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static com.endava.cats.report.ComparisonFixtures.problem;
import static com.endava.cats.report.ComparisonFixtures.report;
import static com.endava.cats.report.ComparisonFixtures.typed;

@QuarkusTest
class FingerprintingConfigTest {

    @TempDir
    Path tempDir;

    @Test
    void shouldTreatAbsentConfigurationAsEmpty() {
        var config = new FingerprintingConfig(null, null, null, null);

        Assertions.assertThat(config).isEqualTo(FingerprintingConfig.EMPTY).hasSameHashCodeAs(FingerprintingConfig.EMPTY);
        Assertions.assertThat(config.isEmpty()).isTrue();
        Assertions.assertThat(config.applyMasks("original")).isEqualTo("original");
        Assertions.assertThat(config.isCustomReplacement("HASH")).isFalse();
        Assertions.assertThat(config.isLibraryFrame("vendor.Router")).isFalse();
        Assertions.assertThat(config.isIgnoredField("node")).isFalse();
        Assertions.assertThat(config.isGenericCode("SERVER_ERROR")).isFalse();
        Assertions.assertThat(config.isGenericProblemType("urn:example:error")).isFalse();
    }

    @Test
    void shouldCompareMaskRulesByPatternTextAndLiteralReplacement() {
        var first = new FingerprintingConfig.MaskRule("session", Pattern.compile("session"), null);
        var same = new FingerprintingConfig.MaskRule("session", Pattern.compile("session"), "   ");
        var differentPattern = new FingerprintingConfig.MaskRule("request", Pattern.compile("request"), "HASH");
        var differentReplacement = new FingerprintingConfig.MaskRule("session", Pattern.compile("session"), "SESSION");

        Assertions.assertThat(first).isEqualTo(same).hasSameHashCodeAs(same)
                .isNotEqualTo(differentPattern).isNotEqualTo(differentReplacement).isNotEqualTo("session");
        var config = new FingerprintingConfig(List.of(first), List.of("vendor"), Set.of("node"), Set.of("ERROR"));
        Assertions.assertThat(config).hasToString("FingerprintingConfig[masks=1, libraryFrames=1, ignoreFields=1, genericCodes=1]");
        Assertions.assertThat(config.applyMasks(null)).isNull();
        Assertions.assertThat(config.applyMasks("")).isEmpty();
        Assertions.assertThat(config.isCustomReplacement(null)).isFalse();
        Assertions.assertThat(config.isCustomReplacement("SESSION")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "vendor, vendor, true",
            "vendor, vendor.Dispatch@Dispatch.java, true",
            "vendor, vendor:dispatch@dispatch.rb, true",
            "vendor, vendor$Internal@Router.java, true",
            "vendor, vendor<Closure>@call.js, true",
            "vendor, vendor#dispatch@dispatch.rb, true",
            "vendor, vendorized.Dispatch@Dispatch.java, false",
            "vendor/router.js, C:\\srv\\VENDOR\\ROUTER.js, true",
            "router.js, /app/root/router.js, true",
            "router.js, ROUTER.JS, true"
    })
    void shouldMatchLibraryNamesAndPathsAtBoundaries(String entry, String location, boolean expected) {
        var config = new FingerprintingConfig(List.of(), List.of(entry), Set.of(), Set.of());

        Assertions.assertThat(config.isLibraryFrame(location)).isEqualTo(expected);
        Assertions.assertThat(config.isLibraryFrame(null)).isFalse();
        Assertions.assertThat(config.isLibraryFrame("")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "https://api.example/errors, https://api.example/errors?status=500, true",
            "https://api.example/errors, https://api.example/errors#fallback, true",
            "https://api.example/errors, https://api.example/errors:unknown, true",
            "https://api.example/errors/, HTTPS://API.EXAMPLE/ERRORS/UNKNOWN, true",
            "urn:example:, urn:example:fallback, true",
            "http://api.example/errors, http://api.example/errors/unknown, true",
            "https://api.example/errors, https://api.example/errors-detail, false"
    })
    void shouldMatchGenericProblemTypesAtUriBoundaries(String prefix, String type, boolean expected) {
        var config = new FingerprintingConfig(List.of(), List.of(), Set.of("node"), Set.of(prefix));

        Assertions.assertThat(config.isGenericProblemType(type)).isEqualTo(expected);
        Assertions.assertThat(config.isGenericCode(type)).isEqualTo(expected);
        Assertions.assertThat(config.isGenericCode(null)).isFalse();
        Assertions.assertThat(config.isGenericCode(" ")).isFalse();
        Assertions.assertThat(config.isGenericProblemType(null)).isFalse();
        Assertions.assertThat(config.isGenericProblemType(" ")).isFalse();
        Assertions.assertThat(config.isIgnoredField(null)).isFalse();
    }

    @Test
    void shouldLoadAllFingerprintingSectionsFromCatsYml() throws IOException {
        Path configPath = tempDir.resolve("cats.yml");
        Files.writeString(configPath, """
                fingerprinting:
                  masks:
                    - "tenant_[a-z0-9]{12}"
                    - pattern: "shard-[a-z]+-\\\\d+"
                      replacement: "SHARD"
                  libraryFrames:
                    - "com.mycompany.platform."
                    - "my_internal_sdk/"
                  ignoreFields:
                    - "serverNode"
                    - "diagnosticCode"
                  genericCodes:
                    - "COMPANY_GENERIC_ERR"
                    - "MyBaseAppException"
                    - "https://api.acme.com/errors/generic"
                """);

        CatsProjectConfig project = CatsProjectConfigLoader.load(configPath, true);
        FingerprintingConfig fp = project.fingerprinting();

        Assertions.assertThat(fp.isEmpty()).isFalse();
        Assertions.assertThat(fp.masks()).hasSize(2);
        Assertions.assertThat(fp.masks().get(0).replacement()).isEqualTo("HASH");
        Assertions.assertThat(fp.masks().get(1).replacement()).isEqualTo("SHARD");
        Assertions.assertThat(fp.libraryFrames()).containsExactly("com.mycompany.platform.", "my_internal_sdk/");
        Assertions.assertThat(fp.ignoreFields()).containsExactly("serverNode", "diagnosticCode");
        Assertions.assertThat(fp.genericCodes()).containsExactly(
                "COMPANY_GENERIC_ERR", "MyBaseAppException", "https://api.acme.com/errors/generic");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "fingerprinting:\n  masks:\n    - \"[unclosed\"",
            "fingerprinting:\n  masks:\n    - \"a*\"",
            "fingerprinting:\n  masks:\n    - \".*\"",
            "fingerprinting:\n  masks:\n    - \"^\"",
            "fingerprinting:\n  masks:\n    - \"\\\\b\"",
            "fingerprinting:\n  masks:\n    - \"(?=a)\"",
            "fingerprinting:\n  masks:\n    - \"   \"",
            "fingerprinting:\n  masks:\n    - pattern: \"foo\"\n      replacement: \"   \"",
            "fingerprinting:\n  unknownKey: []",
            "fingerprinting:\n  libraryFrames:\n    - \"\""
    })
    void shouldRejectInvalidFingerprintingConfiguration(String yaml) throws IOException {
        Path configPath = tempDir.resolve("bad-cats.yml");
        Files.writeString(configPath, yaml);

        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(configPath, true))
                .isInstanceOf(CatsConfigValidationException.class);
    }

    @Test
    void shouldRejectOverlongMaskPatternAndTooManyMaskRules() throws IOException {
        Path longPath = tempDir.resolve("long-pattern.yml");
        Files.writeString(longPath, "fingerprinting:\n  masks:\n    - \"" + "a".repeat(501) + "\"\n");

        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(longPath, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("exceeds 500 characters");

        StringBuilder tooMany = new StringBuilder("fingerprinting:\n  masks:\n");
        for (int i = 0; i < 101; i++) {
            tooMany.append("    - \"tok_").append(i).append("\"\n");
        }
        Path manyPath = tempDir.resolve("too-many.yml");
        Files.writeString(manyPath, tooMany.toString());

        Assertions.assertThatThrownBy(() -> CatsProjectConfigLoader.load(manyPath, true))
                .isInstanceOf(CatsConfigValidationException.class)
                .hasMessageContaining("exceeds maximum of 100 rules");
    }

    @Test
    void shouldHandleSpecialReplacementCharactersAndBoundaryChecks() {
        var config = new FingerprintingConfig(
                List.of(new FingerprintingConfig.MaskRule("tok_[0-9]+", Pattern.compile("tok_[0-9]+"), "<$TOK\\1>")),
                List.of("com.mycompany.platform", "my_internal_sdk/", "vendor_shim.js"),
                Set.of("serverNode"),
                Set.of("COMPANY_GENERIC_ERR", "MyBaseAppException", "https://api.acme.com/errors/generic"));

        Assertions.assertThat(config.applyMasks("Failed on tok_9981")).isEqualTo("Failed on <$TOK\\1>");

        Assertions.assertThat(config.isLibraryFrame("com.mycompany.platform.Filter.run@Filter.java")).isTrue();
        Assertions.assertThat(config.isLibraryFrame("com.mycompany.platformapp.OrderService.run@OrderService.java")).isFalse();
        Assertions.assertThat(config.isLibraryFrame("dispatch@/srv/my_internal_sdk/router.js")).isTrue();
        Assertions.assertThat(config.isLibraryFrame("dispatch@C:\\srv\\my_internal_sdk\\router.js")).isTrue();
        Assertions.assertThat(config.isLibraryFrame("dispatch@C:\\Srv\\My_Internal_SDK\\router.js")).isTrue();
        Assertions.assertThat(config.isLibraryFrame("handle@/app/src/vendor_shim.js")).isTrue();

        Assertions.assertThat(config.isIgnoredField("server_node")).isTrue();
        Assertions.assertThat(config.isIgnoredField("SERVER-NODE")).isTrue();
        Assertions.assertThat(config.isIgnoredField("errorMessage")).isFalse();

        Assertions.assertThat(config.isGenericCode("company-generic-err")).isTrue();
        Assertions.assertThat(config.isGenericCode("com.acme.MyBaseAppException")).isTrue();
        Assertions.assertThat(config.isGenericCode("https://api.acme.com/errors/generic")).isTrue();
        Assertions.assertThat(config.isGenericCode("SPECIFIC_BUSINESS_ERR")).isFalse();
        Assertions.assertThat(config.isGenericProblemType("https://api.acme.com/errors/generic")).isTrue();
        Assertions.assertThat(config.isGenericProblemType("https://api.acme.com/errors/generic/500")).isTrue();
        Assertions.assertThat(config.isGenericProblemType("https://api.acme.com/errors/generic-payment")).isFalse();
    }

    @Test
    void shouldRestoreNestedContextScopesCleanly() {
        var outer = new FingerprintingConfig(List.of(), List.of("com.outer."), Set.of(), Set.of());
        var inner = new FingerprintingConfig(List.of(), List.of("com.inner."), Set.of(), Set.of());

        Assertions.assertThat(FingerprintingContext.current().isEmpty()).isTrue();
        try (var _ = FingerprintingContext.use(outer)) {
            Assertions.assertThat(FingerprintingContext.current().libraryFrames()).containsExactly("com.outer.");
            try (var _ = FingerprintingContext.use(inner)) {
                Assertions.assertThat(FingerprintingContext.current().libraryFrames()).containsExactly("com.inner.");
            }
            Assertions.assertThat(FingerprintingContext.current().libraryFrames()).containsExactly("com.outer.");
        }
        Assertions.assertThat(FingerprintingContext.current().isEmpty()).isTrue();
    }

    @Test
    void shouldApplyMasksLibraryFramesIgnoreFieldsAndGenericCodesEndToEndInExtractionAndMasking() throws IOException {
        Path configPath = tempDir.resolve("e2e-cats.yml");
        Files.writeString(configPath, """
                fingerprinting:
                  masks:
                    - "tenant_[a-z]{10}"
                    - pattern: "shard-[a-z]+-\\\\d+"
                      replacement: "SHARD"
                  libraryFrames:
                    - "com.acme.framework."
                  ignoreFields:
                    - "serverNode"
                    - "diagnosticCode"
                  genericCodes:
                    - "ACME_UNEXPECTED"
                    - "https://api.acme.com/errors/generic"
                """);
        FingerprintingConfig config = CatsProjectConfigLoader.load(configPath, true).fingerprinting();

        try (var _ = FingerprintingContext.use(config)) {
            ErrorSignature masked1 = ErrorSignatureMasker.signatureOf(
                    "{\"message\":\"Timeout for tenant_abcdefghij on 'shard-eu-12'\"}", null, RequestVocabulary.EMPTY);
            ErrorSignature masked2 = ErrorSignatureMasker.signatureOf(
                    "{\"message\":\"Timeout for tenant_zyxwvutsrq on 'shard-us-99'\"}", null, RequestVocabulary.EMPTY);
            Assertions.assertThat(masked1.tokens()).isEqualTo(masked2.tokens());
            Assertions.assertThat(String.join(" ", masked1.tokens())).isEqualTo("Timeout for HASH on 'SHARD'");
            Assertions.assertThat(QuotedFragments.isPinned("'SHARD'")).isFalse();

            String stackBody = """
                    {"message":"boom","trace":"RuntimeException: boom\\n\tat com.acme.framework.Router.dispatch(Router.java:18)\\n\tat com.acme.app.OrderService.create(OrderService.java:42)"}""";
            ErrorSignature stackSig = ErrorSignatureMasker.signatureOf(stackBody, null, RequestVocabulary.EMPTY);
            Assertions.assertThat(stackSig.stackFrame()).isEqualTo("com.acme.app.OrderService.create@OrderService.java:42");
            Assertions.assertThat(StackFrameParser.isLibraryFrame("com.acme.framework.Router.dispatch@Router.java:18")).isTrue();

            ErrorSignature ignored1 = ErrorSignatureMasker.signatureOf(
                    "{\"fault\":\"DB deadlock\",\"serverNode\":\"eu-blue-1\",\"diagnosticCode\":\"DIAG-11\"}", null, RequestVocabulary.EMPTY);
            ErrorSignature ignored2 = ErrorSignatureMasker.signatureOf(
                    "{\"fault\":\"DB deadlock\",\"serverNode\":\"us-green-2\",\"diagnosticCode\":\"DIAG-99\"}", null, RequestVocabulary.EMPTY);
            Assertions.assertThat(ignored1.tokens()).isEqualTo(ignored2.tokens());
            Assertions.assertThat(String.join(" ", ignored1.tokens())).doesNotContain("eu-blue-1", "DIAG-11");
            Assertions.assertThat(ignored1.code()).isEmpty();

            ErrorSignature genericCodeSig = ErrorSignatureMasker.signatureOf(
                    "{\"code\":\"ACME_UNEXPECTED\",\"type\":\"https://api.acme.com/errors/generic\",\"detail\":\"Ledger offline\"}",
                    null, RequestVocabulary.EMPTY);
            Assertions.assertThat(genericCodeSig.code()).isEmpty();

            ErrorSignature truncatedSig = ErrorSignatureMasker.signatureOf(
                    "{\"diagnosticCode\":\"DIAG-99\",\"detail\":\"Ledger offline\",\"tail\":\"cut",
                    null, RequestVocabulary.EMPTY);
            Assertions.assertThat(truncatedSig.code()).isEmpty();
            Assertions.assertThat(String.join(" ", truncatedSig.tokens())).isEqualTo("Ledger offline");

            ErrorSignature xmlIgnored = ErrorSignatureMasker.signatureOf(
                    "<problem><title>DB fail</title><diagnosticCode>DIAG-99</diagnosticCode><detail>Ledger offline</detail></problem>",
                    null, RequestVocabulary.EMPTY);
            Assertions.assertThat(xmlIgnored.code()).isEmpty();
            Assertions.assertThat(String.join(" ", xmlIgnored.tokens())).isEqualTo("Ledger offline");

            ErrorSignature pointerCode = ErrorSignatureMasker.signatureOf(
                    "{\"code\":\"0x0000000104a2b3c4\",\"message\":\"Segfault\"}", null, RequestVocabulary.EMPTY);
            Assertions.assertThat(pointerCode.code()).isEmpty();

            ErrorSignature minBundle = ErrorSignatureMasker.signatureOf(
                    "{\"message\":\"boom\",\"stack\":\"TypeError: boom\\n    at run (/app/dist/app.8f4c2a1b.min.js:1:42)\"}",
                    null, RequestVocabulary.EMPTY);
            Assertions.assertThat(minBundle.stackFrame()).isEqualTo("run@/app/dist/app.HASH.min.js:1");
        }
    }

    @Test
    void shouldApplyFingerprintingRulesDuringCompareCommandAndResetAfterRun() throws IOException {
        Path configPath = tempDir.resolve("compare-cats.yml");
        Files.writeString(configPath, """
                fingerprinting:
                  masks:
                    - "tenant_[a-z]{10}"
                  libraryFrames:
                    - "com.acme.framework."
                  genericCodes:
                    - "ACME_BASE_ERR"
                """);
        CatsProjectConfig project = CatsProjectConfigLoader.load(configPath, true);

        Path baseMask = writeReport("base-mask.json", report(
                typed("p1", "Failed for tenant_abcdefghij", "", "")));
        Path targetMask = writeReport("target-mask.json", report(
                typed("p2", "Failed for tenant_zyxwvutsrq", "", "")));

        CompareCommand maskCmd = compareCommand(project, baseMask, targetMask);
        maskCmd.run();
        Assertions.assertThat(maskCmd.getExitCode()).isEqualTo(CatsExitCode.OK);
        Assertions.assertThat(maskCmd.getLastResult().newOccurrences()).isEmpty();
        Assertions.assertThat(maskCmd.getLastResult().unchangedOccurrences()).hasSize(1);
        Assertions.assertThat(FingerprintingContext.current().isEmpty()).isTrue();

        Path baseLib = writeReport("base-lib.json", report(
                typed("p1", "Bad JSON payload", "CodecError", "com.acme.framework.Codec.decode@Codec.java:44")));
        Path targetLib = writeReport("target-lib.json", report(
                typed("p2", "Missing header codec", "CodecError", "com.acme.framework.Codec.decode@Codec.java:44")));

        CompareCommand libCmd = compareCommand(project, baseLib, targetLib);
        libCmd.run();

        Assertions.assertThat(libCmd.getExitCode()).isEqualTo(CatsExitCode.FINDINGS);
        Assertions.assertThat(libCmd.getLastResult().newOccurrences()).hasSize(1);
        Assertions.assertThat(libCmd.getLastResult().newVariants()).isEmpty();
        Assertions.assertThat(FingerprintingContext.current().isEmpty()).isTrue();

        Problem genericProblem = problem("g1", ProblemKind.ERROR_MESSAGE, 1);
        Problem.Occurrence occ = new Problem.Occurrence("POST /orders", List.of(), List.of("Test 1"), List.of(400), List.of("RemoveFields"));
        Problem.MessageVariant variant = new Problem.MessageVariant("First failure", "ACME_BASE_ERR", "", List.of("Test 1"), List.of("RemoveFields"), "error", null);
        Problem.MessageVariant spacedVariant = new Problem.MessageVariant("First failure", "ACME BASE ERR", "", List.of("Test 1"), List.of("RemoveFields"), "error", null);
        try (var _ = FingerprintingContext.use(project.fingerprinting())) {
            Assertions.assertThat(OccurrenceKey.typed(genericProblem, occ, variant)).isEmpty();
            Assertions.assertThat(OccurrenceKey.typed(genericProblem, occ, spacedVariant)).isEmpty();
            Assertions.assertThat(OccurrenceKey.message(genericProblem, occ, variant, variant.message()).problemId())
                    .contains("code:ACME_BASE_ERR|message:First failure");
        }
    }

    private static CompareCommand compareCommand(CatsProjectConfig project, Path baseline, Path target) {
        CompareCommand cmd = new CompareCommand();
        ConfigOptions opts = new ConfigOptions();
        opts.setProjectConfig(project);
        ReflectionTestUtils.setField(cmd, "configOptions", opts);
        ReflectionTestUtils.setField(cmd, "baseline", baseline.toFile());
        ReflectionTestUtils.setField(cmd, "target", target.toFile());
        ReflectionTestUtils.setField(cmd, "json", true);
        return cmd;
    }

    private Path writeReport(String name, CatsTestReport report) throws IOException {
        Path file = tempDir.resolve(name);
        Files.writeString(file, JsonUtils.GSON.toJson(report));
        return file;
    }
}
