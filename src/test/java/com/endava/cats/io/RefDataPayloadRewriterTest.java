package com.endava.cats.io;

import com.endava.cats.args.AuthArguments;
import com.endava.cats.args.FilesArguments;
import com.endava.cats.args.FilterArguments;
import com.endava.cats.args.ProcessingArguments;
import com.endava.cats.args.ReportingArguments;
import com.endava.cats.fuzzer.special.FunctionalFlowDocument.FieldCorrelationRule;
import com.endava.cats.http.HttpMethod;
import com.endava.cats.model.RequestTarget;
import com.endava.cats.pool.RuntimeResourcePool;
import io.quarkus.test.junit.QuarkusTest;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@QuarkusTest
class RefDataPayloadRewriterTest {
    private FilesArguments filesArguments;
    private ReportingArguments reportingArguments;
    private RefDataPayloadRewriter rewriter;

    @BeforeEach
    void setup() {
        filesArguments = new FilesArguments();
        AuthArguments authArguments = new AuthArguments();
        ReflectionTestUtils.setField(authArguments, "filterArguments", new FilterArguments());
        reportingArguments = new ReportingArguments();
        RuntimeResourcePool pool = new RuntimeResourcePool(new ProcessingArguments(), filesArguments);
        rewriter = new RefDataPayloadRewriter(filesArguments, authArguments, reportingArguments, pool);
    }

    @Test
    void shouldReplaceUnrelatedRefDataPreserveAncestorOfFuzzedFieldAndRemoveMarkedFields() {
        Map<String, Object> pathRef = new LinkedHashMap<>();
        pathRef.put("status", "ACTIVE");
        pathRef.put("nested", Map.of("child", "overwrite"));
        pathRef.put("dropMe", ServiceCaller.CATS_REMOVE_FIELD);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/orders", pathRef));

        ServiceData data = ServiceData.builder()
                .relativePath("/orders")
                .contractPath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .mutationTarget(RequestTarget.body("nested#child"))
                .build();

        String result = rewriter.replacePayloadWithRefData(data,
                "{\"status\":\"OLD\",\"nested\":{\"child\":\"FUZZED\"},\"dropMe\":\"bye\"}");

        Assertions.assertThat(result)
                .contains("\"status\":\"ACTIVE\"")
                .contains("\"child\":\"FUZZED\"")
                .doesNotContain("dropMe")
                .doesNotContain("overwrite");
    }

    @Test
    void shouldBypassReplacementWhenDisabledOrPayloadIsNullString() {
        ServiceData disabled = ServiceData.builder()
                .relativePath("/orders")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .replaceRefData(false)
                .build();

        Assertions.assertThat(rewriter.replacePayloadWithRefData(disabled, "{\"a\":1}")).isEqualTo("{\"a\":1}");
        Assertions.assertThat(rewriter.replacePayloadWithRefData(ServiceData.builder()
                .relativePath("/orders").httpMethod(HttpMethod.POST).contentType("application/json").build(), "null"))
                .isEqualTo("null");
    }

    @Test
    void shouldRegisterSensitiveEnvVarAndIgnoreSpecialMarkers() {
        rewriter.registerSensitiveFieldIfPresent("apiKey", "$$API_KEY", "secret-val");
        rewriter.registerSensitiveFieldIfPresent("removed", "$$API_KEY", ServiceCaller.CATS_REMOVE_FIELD);

        Assertions.assertThat(reportingArguments.getRuntimeSensitiveFields())
                .extracting(ReportingArguments.RuntimeSensitiveField::secretValue)
                .containsExactly("secret-val");
    }

    @Test
    void shouldNotDeleteExactFuzzedFieldOrOverwriteDescendantOfFuzzedParent() {
        Map<String, Object> pathRef = new LinkedHashMap<>();
        pathRef.put("fuzzedDrop", ServiceCaller.CATS_REMOVE_FIELD);
        pathRef.put("amount.currencyCode", "USD");
        pathRef.put("unrelated", "KEEP_REF");
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/payments", pathRef));

        ServiceData data = ServiceData.builder()
                .relativePath("/payments")
                .contractPath("/payments")
                .httpMethod(HttpMethod.POST)
                .contentType("application/json")
                .mutationTarget(RequestTarget.body("fuzzedDrop"))
                .mutationTarget(RequestTarget.body("amount"))
                .build();

        String result = rewriter.replacePayloadWithRefData(data,
                "{\"fuzzedDrop\":\"FUZZ\",\"amount\":{\"currencyCode\":\"ZZZ\"},\"unrelated\":\"OLD\"}");

        Assertions.assertThat(result)
                .contains("\"fuzzedDrop\":\"FUZZ\"")
                .contains("\"currencyCode\":\"ZZZ\"")
                .contains("\"unrelated\":\"KEEP_REF\"")
                .doesNotContain("\"USD\"");
    }

    @Test
    void shouldApplyConfiguredFieldCorrelationsRespectProtectedFieldsAndIgnoreMissingPath() {
        var rule = new FieldCorrelationRule(
                List.of("/orders"), "type == 'EXPRESS'",
                Map.of("priority", "HIGH", "fuzzedField", "OVERWRITTEN"), List.of());
        File corrFile = new File("correlations.yml");
        ReflectionTestUtils.setField(filesArguments, "correlationsFile", corrFile);
        ReflectionTestUtils.setField(filesArguments, "cachedCorrelationsFile", corrFile);
        ReflectionTestUtils.setField(filesArguments, "cachedFileCorrelationRules", List.of(rule));

        ServiceData disabled = ServiceData.builder().relativePath("/orders").httpMethod(HttpMethod.POST)
                .contentType("application/json").replaceRefData(false).build();
        Assertions.assertThat(rewriter.applyConfiguredFieldCorrelations(disabled, "{\"type\":\"EXPRESS\",\"priority\":\"LOW\"}"))
                .contains("\"priority\":\"LOW\"");

        ServiceData enabled = ServiceData.builder().relativePath("/orders").contractPath("/orders")
                .httpMethod(HttpMethod.POST).contentType("application/json")
                .mutationTarget(RequestTarget.body("fuzzedField"))
                .dynamicVariables(Map.of("k", "v")).build();
        String correlated = rewriter.applyConfiguredFieldCorrelations(enabled,
                "{\"type\":\"EXPRESS\",\"priority\":\"LOW\",\"fuzzedField\":\"FUZZ\"}");
        Assertions.assertThat(correlated)
                .contains("\"priority\":\"HIGH\"")
                .contains("\"fuzzedField\":\"FUZZ\"");

        Map<String, Object> missingKeyRef = new LinkedHashMap<>();
        missingKeyRef.put("does.not.exist", "val");
        missingKeyRef.put("nullableField", null);
        ReflectionTestUtils.setField(filesArguments, "refData", Map.of("/missing-key", missingKeyRef));
        ServiceData missingData = ServiceData.builder().relativePath("/missing-key").httpMethod(HttpMethod.POST)
                .contentType("application/json").build();
        String afterMissing = rewriter.replacePayloadWithRefData(missingData, "{\"nullableField\":\"old\"}");
        Assertions.assertThat(afterMissing).contains("\"nullableField\":null");
    }
}
