package com.endava.cats.openapi;

import com.endava.cats.openapi.DiscriminatorValueInference.DiscriminatorContext;
import io.quarkus.test.junit.QuarkusTest;
import io.swagger.v3.oas.models.media.Discriminator;
import io.swagger.v3.oas.models.media.Schema;
import org.assertj.core.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@QuarkusTest
class DiscriminatorValueInferenceTest {

    @Test
    @SuppressWarnings("rawtypes")
    void shouldInferMixedCasingDiscriminatorValuesFromContractEnum() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        Schema<?> base = objectWithDiscriminator("mode");
        schemas.put("DeliveryOption", base);
        schemas.put("Bike", allOfChild("DeliveryOption"));
        schemas.put("AirMail", allOfChild("DeliveryOption"));
        schemas.put("FedEx", allOfChild("DeliveryOption"));
        schemas.put("DroneDrop", allOfChild("DeliveryOption"));

        Schema<?> summary = new Schema<>().type("object");
        summary.addProperty("deliveryOptionMode", stringEnum("BIKE", "AIR_MAIL", "FEDEX", "DRONE_DROP"));
        summary.addProperty("status", stringEnum("QUEUED", "DISPATCHED", "DELIVERED", "CANCELLED"));
        schemas.put("ParcelSummary", summary);

        DiscriminatorValueInference inference = new DiscriminatorValueInference(schemas);
        DiscriminatorContext context = new DiscriminatorContext(base, "DeliveryOption", "mode", List.of());

        Assertions.assertThat(inference.inferMapping(context))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "Bike", "BIKE",
                        "AirMail", "AIR_MAIL",
                        "FedEx", "FEDEX",
                        "DroneDrop", "DRONE_DROP"));
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldStripParentOrCommonSuffixWhenMatchingContractEnum() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        Schema<?> base = objectWithDiscriminator("channel");
        schemas.put("AlertChannel", base);
        schemas.put("EmailAlertChannel", allOfChild("AlertChannel"));
        schemas.put("PushAlertChannel", allOfChild("AlertChannel"));
        schemas.put("VoiceCallAlertChannel", allOfChild("AlertChannel"));
        schemas.put("Sms", allOfChild("AlertChannel"));

        Schema<?> auditLog = new Schema<>().type("object");
        auditLog.addProperty("channelKind", stringEnum("EMAIL", "PUSH", "VOICE_CALL", "SMS"));
        schemas.put("AlertAuditEntry", auditLog);

        DiscriminatorValueInference inference = new DiscriminatorValueInference(schemas);
        DiscriminatorContext context = new DiscriminatorContext(base, "AlertChannel", "channel", List.of());

        Assertions.assertThat(inference.inferMapping(context))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "EmailAlertChannel", "EMAIL",
                        "PushAlertChannel", "PUSH",
                        "VoiceCallAlertChannel", "VOICE_CALL",
                        "Sms", "SMS"));
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldInferFromFormattedTokensInParentDescriptionWhenNoEnumExists() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        Schema<?> base = objectWithDiscriminator("mode");
        base.setDescription("""
                Shipping mode for the parcel. Supported values:
                - **BIKE**: local bicycle courier
                - **AIR_MAIL**: international air freight
                - **FEDEX**: FedEx express overnight shipping
                - **DRONE_DROP**: autonomous aerial drop
                """);
        schemas.put("DeliveryOption", base);
        schemas.put("Bike", allOfChild("DeliveryOption"));
        schemas.put("AirMail", allOfChild("DeliveryOption"));
        schemas.put("FedEx", allOfChild("DeliveryOption"));
        schemas.put("DroneDrop", allOfChild("DeliveryOption"));

        DiscriminatorValueInference inference = new DiscriminatorValueInference(schemas);
        DiscriminatorContext context = new DiscriminatorContext(base, "DeliveryOption", "mode", List.of());

        Assertions.assertThat(inference.inferValue("FedEx", context)).contains("FEDEX");
        Assertions.assertThat(inference.inferValue("AirMail", context)).contains("AIR_MAIL");
        Assertions.assertThat(inference.inferValue("Bike", context)).contains("BIKE");
        Assertions.assertThat(inference.inferValue("DroneDrop", context)).contains("DRONE_DROP");
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldInferFromBacktickTokensInDiscriminatorPropertyDescription() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        Schema<?> prop = new Schema<>().type("string")
                .description("Accepted discriminators: `SOLAR_SAIL`, `IONDRIVE`, `WARP_CORE`");
        Schema<?> base = new Schema<>().type("object")
                .discriminator(new Discriminator().propertyName("engineType"))
                .addProperty("engineType", prop);
        schemas.put("Propulsion", base);
        schemas.put("SolarSail", allOfChild("Propulsion"));
        schemas.put("IonDrive", allOfChild("Propulsion"));
        schemas.put("WarpCore", allOfChild("Propulsion"));

        DiscriminatorValueInference inference = new DiscriminatorValueInference(schemas);
        DiscriminatorContext context = new DiscriminatorContext(base, null, "engineType", List.of());

        Assertions.assertThat(inference.inferMapping(context))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        "SolarSail", "SOLAR_SAIL",
                        "IonDrive", "IONDRIVE",
                        "WarpCore", "WARP_CORE"));
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldRejectLowPrecisionEnumsAndSingleSiblingGroups() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        Schema<?> singleBase = objectWithDiscriminator("kind");
        schemas.put("SingleBase", singleBase);
        schemas.put("Alpha", allOfChild("SingleBase"));

        Schema<?> wideBase = objectWithDiscriminator("kind");
        schemas.put("WideBase", wideBase);
        schemas.put("AlphaItem", allOfChild("WideBase"));
        schemas.put("BetaItem", allOfChild("WideBase"));

        Schema<?> hugeEnumHolder = new Schema<>().type("object");
        hugeEnumHolder.addProperty("tags", stringEnum(
                "ALPHA_ITEM", "BETA_ITEM", "ALPHA", "GAMMA", "DELTA", "EPSILON", "ZETA", "ETA", "THETA"));
        schemas.put("HugeEnumHolder", hugeEnumHolder);

        DiscriminatorValueInference inference = new DiscriminatorValueInference(schemas);

        Assertions.assertThat(inference.inferMapping(new DiscriminatorContext(singleBase, "SingleBase", "kind", List.of())))
                .isEmpty();
        Assertions.assertThat(inference.inferMapping(new DiscriminatorContext(wideBase, "WideBase", "kind", List.of())))
                .isEmpty();
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldExcludeAmbiguousDuplicateEnumValuesAndConflictingTiedEnums() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        Schema<?> base = objectWithDiscriminator("kind");
        schemas.put("Sensor", base);
        schemas.put("GeoTag", allOfChild("Sensor"));
        schemas.put("BioScan", allOfChild("Sensor"));

        Schema<?> first = new Schema<>().type("object");
        first.addProperty("code", stringEnum("GEO_TAG", "BIOSCAN"));
        Schema<?> second = new Schema<>().type("object");
        second.addProperty("label", stringEnum("GEOTAG", "BIOSCAN"));
        Schema<?> duplicate = new Schema<>().type("object");
        duplicate.addProperty("dup", stringEnum("GEO_TAG", "GEOTAG", "BIOSCAN"));
        schemas.put("FirstDto", first);
        schemas.put("SecondDto", second);
        schemas.put("DuplicateDto", duplicate);

        DiscriminatorValueInference inference = new DiscriminatorValueInference(schemas);
        DiscriminatorContext context = new DiscriminatorContext(base, "Sensor", "kind", List.of());

        Assertions.assertThat(inference.inferMapping(context)).isEmpty();
    }

    @Test
    @SuppressWarnings("rawtypes")
    void shouldFilterPolymorphicBaseFromParentOneOfRefsAndIsolateDescriptionCacheEntries() {
        Map<String, Schema> schemas = new LinkedHashMap<>();
        Schema<?> base = objectWithDiscriminator("mode");
        schemas.put("DeliveryOption", base);
        schemas.put("FedEx", allOfChild("DeliveryOption"));
        schemas.put("AirMail", allOfChild("DeliveryOption"));

        Schema<?> oneOfWithoutDesc = new Schema<>().oneOf(List.of(
                new Schema<>().$ref("#/components/schemas/DeliveryOption"),
                new Schema<>().$ref("#/components/schemas/FedEx"),
                new Schema<>().$ref("#/components/schemas/AirMail")));
        Schema<?> oneOfWithDesc = new Schema<>().oneOf(List.of(
                        new Schema<>().$ref("#/components/schemas/DeliveryOption"),
                        new Schema<>().$ref("#/components/schemas/FedEx"),
                        new Schema<>().$ref("#/components/schemas/AirMail")))
                .description("- **FEDEX**: express\n- **AIR_MAIL**: air freight");

        DiscriminatorValueInference inference = new DiscriminatorValueInference(schemas);

        Assertions.assertThat(inference.inferMapping(new DiscriminatorContext(oneOfWithoutDesc, null, "mode", List.of())))
                .isEmpty();
        Assertions.assertThat(inference.inferMapping(new DiscriminatorContext(oneOfWithDesc, null, "mode", List.of())))
                .containsExactlyInAnyOrderEntriesOf(Map.of("FedEx", "FEDEX", "AirMail", "AIR_MAIL"));
    }

    @ParameterizedTest
    @CsvSource(value = {
            "AirMail,airmail",
            "AIR_MAIL,airmail",
            "air-mail,airmail",
            "OAuth2Token,oauth2token",
            "null,''"
    }, nullValues = "null")
    void shouldNormalizeIdentifiers(String input, String expected) {
        Assertions.assertThat(DiscriminatorValueInference.normalizeIdentifier(input)).isEqualTo(expected);
    }

    private static Schema<?> objectWithDiscriminator(String propertyName) {
        return new Schema<>().type("object")
                .discriminator(new Discriminator().propertyName(propertyName))
                .addProperty(propertyName, new Schema<>().type("string"))
                .required(List.of(propertyName));
    }

    private static Schema<?> allOfChild(String parentName) {
        return new Schema<>().allOf(List.of(
                new Schema<>().$ref("#/components/schemas/" + parentName),
                new Schema<>().type("object").addProperty("detail", new Schema<>().type("string"))));
    }

    private static Schema<?> stringEnum(String... values) {
        Schema<Object> schema = new Schema<>().type("string");
        schema.setEnum(List.of((Object[]) values));
        return schema;
    }
}
