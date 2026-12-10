package com.endava.cats.fuzzer.contract;

import com.endava.cats.annotations.Linter;
import com.endava.cats.context.CatsGlobalContext;
import com.endava.cats.fuzzer.contract.base.BaseLinter;
import com.endava.cats.logging.PrettyLogger;
import com.endava.cats.logging.PrettyLoggerFactory;
import com.endava.cats.model.FuzzingData;
import com.endava.cats.openapi.raw.RawNodeLocation;
import com.endava.cats.openapi.raw.RawOpenApiDocument;
import com.endava.cats.openapi.raw.RefResolution;
import com.endava.cats.report.TestCaseListener;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.inject.Singleton;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Linter
@Singleton
public class UnresolvedRefAndSiblingsLinter extends BaseLinter {
    private static final String REF_KEY = "$ref";
    private final PrettyLogger log = PrettyLoggerFactory.getLogger(this.getClass());
    private final CatsGlobalContext globalContext;

    public UnresolvedRefAndSiblingsLinter(TestCaseListener tcl, CatsGlobalContext globalContext) {
        super(tcl);
        this.globalContext = globalContext;
    }

    @Override
    public void process(FuzzingData data) {
        testCaseListener.addScenario(log, "Check that all local and relative $ref pointers resolve and OpenAPI 3.0 $ref objects have no sibling keywords");
        testCaseListener.addExpectedResult(log, "Every $ref must resolve to an existing target and OpenAPI 3.0 $ref objects must not declare ignored sibling keywords");
        super.addDefaultsForPathAgnosticFuzzers();

        Optional<RawOpenApiDocument> rawDocOpt = globalContext.getRawOpenApiDocument();
        if (rawDocOpt.isEmpty()) {
            testCaseListener.skipTest(log, "Raw OpenAPI document is not available");
            return;
        }

        List<String> violations = collectViolations(rawDocOpt.get());
        if (violations.isEmpty()) {
            testCaseListener.reportResultInfo(log, data, "All $ref targets resolve cleanly and have no illegal sibling keywords");
        } else {
            testCaseListener.reportResultError(log, data, "Broken $ref pointers or illegal OAS 3.0 $ref siblings found", String.join("\n", violations));
        }
    }

    private static List<String> collectViolations(RawOpenApiDocument rawDoc) {
        List<String> violations = new ArrayList<>();
        rawDoc.walkObjects((loc, node) -> inspectNode(rawDoc, loc, node, violations));
        return violations;
    }

    private static void inspectNode(RawOpenApiDocument rawDoc, RawNodeLocation loc, JsonNode node, List<String> violations) {
        JsonNode refNode = node.get(REF_KEY);
        if (refNode == null || !refNode.isTextual() || RawOpenApiDocument.isInsideSampleValue(loc.pointer())) {
            return;
        }
        String ref = refNode.asText();
        checkRefResolution(rawDoc, loc, ref, violations);
        if (rawDoc.isOpenApi30()) {
            checkRefSiblings(loc, ref, node, violations);
        }
    }

    private static void checkRefResolution(RawOpenApiDocument rawDoc, RawNodeLocation loc, String ref, List<String> violations) {
        RefResolution resolution = rawDoc.resolveRef(loc.file(), ref);
        if (resolution.status() == RefResolution.Status.MISSING_FILE) {
            violations.add("Unresolved $ref '%s' at '%s': target file not found".formatted(ref, loc.formatted()));
        } else if (resolution.status() == RefResolution.Status.MISSING_POINTER) {
            violations.add("Unresolved $ref '%s' at '%s': target pointer does not exist".formatted(ref, loc.formatted()));
        }
    }

    private static void checkRefSiblings(RawNodeLocation loc, String ref, JsonNode node, List<String> violations) {
        List<String> siblings = node.properties().stream()
                .map(Map.Entry::getKey)
                .filter(key -> !REF_KEY.equals(key))
                .toList();
        if (!siblings.isEmpty()) {
            violations.add("OpenAPI 3.0 $ref '%s' at '%s' has ignored sibling keywords %s".formatted(ref, loc.formatted(), siblings));
        }
    }

    @Override
    protected String runKey(FuzzingData data) {
        return "unresolved-ref-and-siblings-linter";
    }

    @Override
    public String description() {
        return "detects unresolved local or relative external $ref pointers and illegal sibling keywords alongside $ref in OpenAPI 3.0 specifications";
    }
}
