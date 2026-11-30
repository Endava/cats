package com.endava.cats.report.sarif;

import com.google.gson.annotations.SerializedName;

import java.util.List;
import java.util.Map;

/**
 * Immutable OASIS SARIF 2.1.0 data transfer objects serialized to {@code cats-report.sarif}.
 */
public final class SarifModels {
    public static final String SARIF_SCHEMA_URI = "https://json.schemastore.org/sarif-2.1.0.json";
    public static final String SARIF_VERSION = "2.1.0";

    private SarifModels() {
    }

    public record SarifLog(@SerializedName("$schema") String schema, String version, List<SarifRun> runs) {
    }

    public record SarifRun(SarifTool tool, List<SarifResult> results) {
    }

    public record SarifTool(SarifDriver driver) {
    }

    public record SarifDriver(String name, String version, String informationUri, List<SarifRule> rules) {
    }

    public record SarifRule(String id, SarifMessage shortDescription, Map<String, Object> properties) {
    }

    public record SarifResult(String ruleId, String level, SarifMessage message,
                              List<SarifLocation> locations,
                              Map<String, String> partialFingerprints,
                              Map<String, Object> properties) {
    }

    public record SarifMessage(String text) {
    }

    public record SarifLocation(SarifPhysicalLocation physicalLocation, List<SarifLogicalLocation> logicalLocations) {
    }

    public record SarifPhysicalLocation(SarifArtifactLocation artifactLocation, SarifRegion region) {
    }

    public record SarifArtifactLocation(String uri) {
    }

    public record SarifRegion(int startLine, Integer startColumn) {
    }

    public record SarifLogicalLocation(String name, String fullyQualifiedName, String kind) {
    }
}
